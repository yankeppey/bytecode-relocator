// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

package eu.buney.bytecoderelocator.android

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.util.jar.JarFile

/**
 * Scans the rewritten AAR for any residual occurrences of the "from" package prefixes.
 * Two tiers of finding:
 *
 * **Errors (fail the build)** — residuals in scopes the relocator is supposed to own:
 * - Every `.class` file inside the AAR's `classes.jar`, byte-level search for the
 *   slash-form prefix (e.g. `org/foo/`). Catches missed bytecode references and any
 *   `kotlin.Metadata.d2` payload entry not rewritten by the relocator.
 *
 * **Warnings (logged, do not fail)** — residuals in scopes the relocator does NOT
 * rewrite, surfaced so the consumer knows about them and can decide what to do:
 * - Dot-form prefix (e.g. `org.foo.`) in `.class` bytes — catches string literals
 *   like `Class.forName("org.foo.X")` that bytecode relocation cannot reach.
 * - Dot-form prefix in `AndroidManifest.xml`, `proguard.txt`, `consumer-proguard.txt`,
 *   `R.txt` — catches activity references, keep rules, and similar that the consumer
 *   may need to address manually (or by extending the relocator's scope).
 *
 * This split keeps the build-failure contract scoped to the relocator's mechanical
 * responsibility, while still informing the consumer of related issues the relocator's
 * scope doesn't currently cover.
 */
public abstract class VerifyRelocationTask : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    public abstract val inputAar: RegularFileProperty

    @get:Input
    public abstract val rules: MapProperty<String, String>

    @TaskAction
    public fun verify() {
        val ruleKeys = rules.get().keys
        if (ruleKeys.isEmpty()) return

        // Slash-form catches bytecode constant pool references (`Lorg/foo/...`)
        // and `kotlin.Metadata.d2` JVM signatures — the relocator's primary scope.
        // Dot-form catches anything *outside* that scope: string literals inside
        // bytecode (Class.forName), proguard keep rules, manifest XML attributes.
        val slashNeedles = ruleKeys.map { it.toByteArray(Charsets.US_ASCII) }
        val dotNeedles = ruleKeys.map {
            it.removeSuffix("/").replace('/', '.').toByteArray(Charsets.US_ASCII)
        }

        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val aarFile = inputAar.get().asFile

        JarFile(aarFile).use { aar ->
            val entries = aar.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val bytes = aar.getInputStream(entry).use { it.readBytes() }
                when {
                    entry.name == CLASSES_JAR ->
                        scanInnerClassesJar(bytes, slashNeedles, dotNeedles, ruleKeys, errors, warnings)
                    isTextArtifact(entry.name) ->
                        scanText(entry.name, bytes, dotNeedles, ruleKeys, warnings)
                }
            }
        }

        if (warnings.isNotEmpty()) {
            logger.warn(buildString {
                appendLine("bytecode-relocator: ${warnings.size} reference(s) to the relocator's 'from' prefix " +
                    "found in scopes the relocator does not rewrite (${aarFile.name}).")
                appendLine("These don't fail the build, but you may want to address them by either updating " +
                    "the source / build config, or extending the relocator's scope.")
                warnings.take(MAX_REPORTED).forEach { appendLine("  - $it") }
                if (warnings.size > MAX_REPORTED) {
                    appendLine("  ... ${warnings.size - MAX_REPORTED} more")
                }
            })
        }

        if (errors.isNotEmpty()) {
            throw GradleException(buildString {
                appendLine("bytecode-relocator: ${errors.size} residual bytecode reference(s) to relocated " +
                    "prefix(es) found in ${aarFile.name}.")
                appendLine("Configured rules:")
                rules.get().forEach { (from, to) ->
                    appendLine("  ${dotForm(from)} -> ${dotForm(to)}")
                }
                appendLine("Errors:")
                errors.take(MAX_REPORTED).forEach { appendLine("  - $it") }
                if (errors.size > MAX_REPORTED) {
                    appendLine("  ... ${errors.size - MAX_REPORTED} more")
                }
            })
        }
    }

    private fun scanInnerClassesJar(
        classesJarBytes: ByteArray,
        slashNeedles: List<ByteArray>,
        dotNeedles: List<ByteArray>,
        ruleKeys: Set<String>,
        errors: MutableList<String>,
        warnings: MutableList<String>,
    ) {
        val tempIn = File.createTempFile("verify-classes-in", ".jar")
        try {
            tempIn.writeBytes(classesJarBytes)
            JarFile(tempIn).use { jar ->
                val entries = jar.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.endsWith(CLASS_EXT)) continue
                    val classBytes = jar.getInputStream(entry).use { it.readBytes() }
                    slashNeedles.forEachIndexed { idx, needle ->
                        if (containsSubsequence(classBytes, needle)) {
                            errors += "classes.jar/${entry.name}: bytecode contains '${stringify(needle)}' " +
                                "(rule: ${dotForm(ruleKeys.elementAt(idx))})"
                        }
                    }
                    dotNeedles.forEachIndexed { idx, needle ->
                        if (containsSubsequence(classBytes, needle)) {
                            warnings += "classes.jar/${entry.name}: bytecode contains string literal " +
                                "'${stringify(needle)}' (rule: ${dotForm(ruleKeys.elementAt(idx))})"
                        }
                    }
                }
            }
        } finally {
            tempIn.delete()
        }
    }

    private fun scanText(
        name: String,
        bytes: ByteArray,
        dotNeedles: List<ByteArray>,
        ruleKeys: Set<String>,
        warnings: MutableList<String>,
    ) {
        dotNeedles.forEachIndexed { idx, needle ->
            if (containsSubsequence(bytes, needle)) {
                warnings += "$name: text contains '${stringify(needle)}' " +
                    "(rule: ${dotForm(ruleKeys.elementAt(idx))})"
            }
        }
    }

    private fun isTextArtifact(name: String): Boolean =
        name == "AndroidManifest.xml" ||
            name == "proguard.txt" ||
            name == "consumer-proguard.txt" ||
            name == "R.txt"

    private fun containsSubsequence(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        val first = needle[0]
        outer@ for (i in 0..haystack.size - needle.size) {
            if (haystack[i] != first) continue
            for (j in 1 until needle.size) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun stringify(bytes: ByteArray): String = String(bytes, Charsets.US_ASCII)

    private fun dotForm(slashPrefix: String): String =
        slashPrefix.removeSuffix("/").replace('/', '.')

    private companion object {
        const val CLASSES_JAR = "classes.jar"
        const val CLASS_EXT = ".class"
        const val MAX_REPORTED = 20
    }
}
