// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

package eu.buney.bytecoderelocator.android

import eu.buney.bytecoderelocator.core.ClassRelocator
import eu.buney.bytecoderelocator.core.PackageRemapper
import org.gradle.api.DefaultTask
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.BufferedOutputStream
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/**
 * AGP `transform` task: consumes the variant's compiled CLASSES (a list of project
 * directories and JARs) and produces a single relocated JAR. AGP wires inputs and
 * output via `variant.artifacts.forScope(PROJECT).toTransform(CLASSES, ...)` — see
 * [RelocatePlugin] for the registration site.
 *
 * Operating at the per-module CLASSES artifact means the transform feeds into both
 * the AAR-bundling pipeline AND the variant's unit-test compile classpath. Consumers
 * that depend on the project rather than the published Maven artifact see the
 * relocated signatures too.
 *
 * Configuration-cache compatible: all inputs/outputs are declared via Gradle Property
 * types; no Project state is captured at execution time.
 */
@CacheableTask
public abstract class RelocateClassesTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val inputJars: ListProperty<RegularFile>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val inputDirs: ListProperty<Directory>

    /** Slash-separated, slash-terminated package prefix mapping, e.g.
     *  `"org/foo/" -> "com/bar/foo/"`. Set by the plugin from the
     *  [RelocateExtension.rules] property. */
    @get:Input
    public abstract val rules: MapProperty<String, String>

    @get:OutputFile
    public abstract val output: RegularFileProperty

    @TaskAction
    public fun run() {
        val remapper = PackageRemapper(rules.get())
        val relocator = ClassRelocator(remapper)
        val outFile = output.get().asFile
        outFile.parentFile?.mkdirs()

        val seen = mutableSetOf<String>()
        JarOutputStream(BufferedOutputStream(outFile.outputStream())).use { jar ->
            for (dir in inputDirs.get()) {
                relocateDir(dir.asFile, jar, relocator, remapper, seen)
            }
            for (regular in inputJars.get()) {
                relocateJar(regular.asFile, jar, relocator, remapper, seen)
            }
        }
    }

    private fun relocateDir(
        root: File,
        out: JarOutputStream,
        relocator: ClassRelocator,
        remapper: PackageRemapper,
        seen: MutableSet<String>,
    ) {
        if (!root.isDirectory) return
        root.walkTopDown().filter { it.isFile }.forEach { file ->
            val relPath = file.toRelativeString(root).replace('\\', '/')
            val targetPath = relocateEntryName(relPath, remapper)
            if (!seen.add(targetPath)) return@forEach
            val outBytes = transformBytes(file.readBytes(), relPath, relocator)
            writeEntry(out, targetPath, outBytes)
        }
    }

    private fun relocateJar(
        jarFile: File,
        out: JarOutputStream,
        relocator: ClassRelocator,
        remapper: PackageRemapper,
        seen: MutableSet<String>,
    ) {
        JarFile(jarFile).use { input ->
            val entries = input.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val targetPath = relocateEntryName(entry.name, remapper)
                if (!seen.add(targetPath)) continue
                val raw = input.getInputStream(entry).use { it.readBytes() }
                val outBytes = transformBytes(raw, entry.name, relocator)
                writeEntry(out, targetPath, outBytes)
            }
        }
    }

    private fun transformBytes(
        bytes: ByteArray,
        path: String,
        relocator: ClassRelocator,
    ): ByteArray = if (path.endsWith(".class")) relocator.relocate(bytes) else bytes

    private fun writeEntry(out: JarOutputStream, name: String, bytes: ByteArray) {
        out.putNextEntry(JarEntry(name))
        out.write(bytes)
        out.closeEntry()
    }

    /**
     * If the entry is a class file under a relocated package, the entry's path
     * (the JAR layout / directory layout) must be rewritten too — the JVM
     * looks up classes by both their internal name and their entry path.
     */
    private fun relocateEntryName(name: String, remapper: PackageRemapper): String {
        if (!name.endsWith(".class")) return name
        val internal = name.removeSuffix(".class")
        return remapper.map(internal) + ".class"
    }
}
