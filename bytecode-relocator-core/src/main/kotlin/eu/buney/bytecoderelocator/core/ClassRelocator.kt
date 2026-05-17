// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

package eu.buney.bytecoderelocator.core

import kotlin.metadata.jvm.KotlinClassMetadata
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.commons.ClassRemapper

private const val METADATA_DESC = "Lkotlin/Metadata;"
private const val ASM_API = Opcodes.ASM9

/**
 * Rewrites a single class file's bytecode in lockstep with its `kotlin.Metadata`
 * annotation. One must not happen without the other — otherwise the metadata
 * desyncs from the bytecode and reflection-based tools (kotlin-reflect,
 * kotlinx.serialization, …) break in subtle ways.
 *
 * Pipeline:
 *
 *     ClassReader → MetadataInterceptor → ClassRemapper → ClassWriter
 *
 * Why the interceptor: ASM's `ClassRemapper` rewrites the JVM constant pool,
 * descriptors, and signatures, but it does NOT remap `String` values inside
 * annotation arrays — `Remapper.mapValue` is type-aware and passes Strings
 * through unchanged. So the `d1` / `d2` `String[]` payload of `kotlin.Metadata`,
 * which protobuf-encodes the Kotlin view of the class and its types, would end
 * up untouched: bytecode references move to the new package while the metadata
 * still names the old one. The interceptor captures the original payload,
 * decodes it via [KotlinClassMetadata], walks the Km tree with [KmRewriter],
 * re-encodes, and emits the replacement annotation on the writer.
 */
public class ClassRelocator(private val remapper: PackageRemapper) {

    public fun relocate(classBytes: ByteArray): ByteArray {
        val reader = ClassReader(classBytes)
        // COMPUTE_MAXS not needed: this transform only renames, never adds bytecode.
        val writer = ClassWriter(0)
        val classRemapper = ClassRemapper(writer, remapper)
        val interceptor = MetadataInterceptor(remapper, classRemapper)
        reader.accept(interceptor, 0)
        return writer.toByteArray()
    }
}

/**
 * Catches the `kotlin.Metadata` annotation, rewrites it via kotlin-metadata-jvm,
 * and emits the replacement on the downstream visitor. `ClassRemapper` passes
 * `@Metadata` through untouched (its `String[]` payloads aren't remapped — see
 * [ClassRelocator]'s kdoc), so this pass is the only thing that keeps Kotlin's
 * view of the class in sync with the relocated bytecode.
 */
private class MetadataInterceptor(
    private val remapper: PackageRemapper,
    next: ClassVisitor,
) : ClassVisitor(ASM_API, next) {

    override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
        if (descriptor != METADATA_DESC) {
            return super.visitAnnotation(descriptor, visible)
        }
        // Capture the raw values, then on visitEnd of the annotation, rewrite
        // them and emit a fresh annotation on the downstream writer.
        return MetadataCapture(remapper, super.visitAnnotation(descriptor, visible))
    }
}

private class MetadataCapture(
    private val remapper: PackageRemapper,
    /** Where the rewritten annotation will be written. May be null if the next
     *  visitor doesn't care, in which case the result is discarded. */
    private val target: AnnotationVisitor?,
) : AnnotationVisitor(ASM_API, /* delegate = */ null) {

    private var kind: Int = 1
    private var metadataVersion: IntArray = IntArray(0)
    private var packageName: String = ""
    private var extraString: String = ""
    private var extraInt: Int = 0
    private val data1 = mutableListOf<String>()
    private val data2 = mutableListOf<String>()

    override fun visit(name: String?, value: Any) {
        when (name) {
            "k" -> kind = value as Int
            "mv" -> metadataVersion = value as IntArray
            "pn" -> packageName = value as String
            "xs" -> extraString = value as String
            "xi" -> extraInt = value as Int
        }
    }

    override fun visitArray(name: String?): AnnotationVisitor? = when (name) {
        "d1" -> StringArrayCollector(data1)
        "d2" -> StringArrayCollector(data2)
        else -> null
    }

    override fun visitEnd() {
        val rebuilt = buildOriginalMetadata()
        val rewritten = rewriteMetadata(rebuilt) ?: rebuilt
        emit(rewritten)
    }

    private fun buildOriginalMetadata(): Metadata = Metadata(
        kind = kind,
        metadataVersion = metadataVersion,
        data1 = data1.toTypedArray(),
        data2 = data2.toTypedArray(),
        extraString = extraString,
        packageName = packageName,
        extraInt = extraInt,
    )

    private fun rewriteMetadata(metadata: Metadata): Metadata? {
        val parsed = try {
            KotlinClassMetadata.readStrict(metadata)
        } catch (t: Throwable) {
            // Future or unsupported metadata version — pass through untouched.
            // This means the class's metadata stays out of sync with the
            // rewritten bytecode for that one class. Bumping the
            // kotlin-metadata-jvm version on this plugin's classpath fixes it.
            return null
        }
        val rewriter = KmRewriter(remapper)
        return when (parsed) {
            is KotlinClassMetadata.Class -> {
                rewriter.rewriteClass(parsed.kmClass)
                parsed.write()
            }
            is KotlinClassMetadata.FileFacade -> {
                rewriter.rewritePackage(parsed.kmPackage)
                parsed.write()
            }
            is KotlinClassMetadata.MultiFileClassPart -> {
                rewriter.rewritePackage(parsed.kmPackage)
                parsed.write()
            }
            is KotlinClassMetadata.SyntheticClass -> {
                parsed.kmLambda?.let(rewriter::rewriteLambda)
                parsed.write()
            }
            is KotlinClassMetadata.MultiFileClassFacade,
            is KotlinClassMetadata.Unknown -> null
        }
    }

    private fun emit(metadata: Metadata) {
        val av = target ?: return
        av.visit("k", metadata.kind)
        av.visitArray("mv")?.run {
            metadata.metadataVersion.forEach { visit(null, it) }
            visitEnd()
        }
        av.visitArray("d1")?.run {
            metadata.data1.forEach { visit(null, it) }
            visitEnd()
        }
        av.visitArray("d2")?.run {
            metadata.data2.forEach { visit(null, it) }
            visitEnd()
        }
        if (metadata.extraString.isNotEmpty()) av.visit("xs", metadata.extraString)
        if (metadata.packageName.isNotEmpty()) av.visit("pn", metadata.packageName)
        if (metadata.extraInt != 0) av.visit("xi", metadata.extraInt)
        av.visitEnd()
    }

    private class StringArrayCollector(private val sink: MutableList<String>) :
        AnnotationVisitor(ASM_API, null) {
        override fun visit(name: String?, value: Any) {
            sink.add(value as String)
        }
    }
}
