// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

package eu.buney.bytecoderelocator.core

import kotlin.metadata.KmClass
import kotlin.metadata.KmClassifier
import kotlin.metadata.KmConstructor
import kotlin.metadata.KmFunction
import kotlin.metadata.KmLambda
import kotlin.metadata.KmPackage
import kotlin.metadata.KmProperty
import kotlin.metadata.KmType
import kotlin.metadata.KmTypeAlias
import kotlin.metadata.KmTypeParameter
import kotlin.metadata.KmValueParameter
import kotlin.metadata.jvm.JvmFieldSignature
import kotlin.metadata.jvm.JvmMethodSignature
import kotlin.metadata.jvm.fieldSignature
import kotlin.metadata.jvm.getterSignature
import kotlin.metadata.jvm.setterSignature
import kotlin.metadata.jvm.signature
import kotlin.metadata.jvm.syntheticMethodForAnnotations
import kotlin.metadata.jvm.syntheticMethodForDelegate

/**
 * Walks a Kotlin metadata tree (`KmClass` / `KmPackage` / `KmLambda`) and
 * applies a [PackageRemapper] to every name reference.
 *
 * Why this exists: ASM's `ClassRemapper` rewrites bytecode descriptors and the
 * JVM constant pool, but `kotlin.Metadata` stores its own protobuf-encoded view
 * of the class and its types. Without a parallel pass, the metadata desyncs from
 * the bytecode — kotlin-reflect, kotlinx.serialization, and other
 * introspection-based tools then break in subtle ways.
 *
 * The kotlin-metadata-jvm library exposes mutable Km* properties expressly for
 * this kind of rewriter; this is the supported path.
 *
 * Coverage: class declarations (including inline classes, sealed subclasses,
 * type aliases, nested-class lists), file-level packages (`KmPackage`), and
 * synthetic-class lambdas. Type parameters of the enclosing declaration are not
 * rewritten — they're identified by id, not name. Property/function JVM
 * signatures are rewritten so kotlin-reflect resolves property and method types
 * against the relocated classes at runtime.
 *
 * Not covered: context receivers (KEEP-259) — that metadata API was deprecated
 * when context receivers were superseded by context parameters and the
 * replacement API hasn't stabilised. Exposing them here would tie the rewriter
 * to a moving Kotlin API surface; can be added once the replacement is stable.
 */
public class KmRewriter(private val remapper: PackageRemapper) {

    public fun rewriteClass(km: KmClass) {
        km.name = remapper.mapKmName(km.name)
        km.typeParameters.forEach(::rewriteTypeParameter)
        km.supertypes.forEach(::rewriteType)
        km.constructors.forEach(::rewriteConstructor)
        km.functions.forEach(::rewriteFunction)
        km.properties.forEach(::rewriteProperty)
        km.typeAliases.forEach(::rewriteTypeAlias)
        km.inlineClassUnderlyingType?.let(::rewriteType)
        for (i in km.sealedSubclasses.indices) {
            km.sealedSubclasses[i] = remapper.mapKmName(km.sealedSubclasses[i])
        }
        // nestedClasses, enumEntries, companionObject hold unqualified short names — no rewriting needed.
    }

    public fun rewritePackage(km: KmPackage) {
        km.functions.forEach(::rewriteFunction)
        km.properties.forEach(::rewriteProperty)
        km.typeAliases.forEach(::rewriteTypeAlias)
    }

    public fun rewriteLambda(km: KmLambda) {
        rewriteFunction(km.function)
    }

    private fun rewriteType(type: KmType) {
        when (val c = type.classifier) {
            is KmClassifier.Class -> type.classifier = KmClassifier.Class(remapper.mapKmName(c.name))
            is KmClassifier.TypeAlias -> type.classifier = KmClassifier.TypeAlias(remapper.mapKmName(c.name))
            is KmClassifier.TypeParameter -> { /* identified by id, no name to rewrite */ }
        }
        type.arguments.forEach { arg -> arg.type?.let(::rewriteType) }
        type.abbreviatedType?.let(::rewriteType)
        type.outerType?.let(::rewriteType)
        type.flexibleTypeUpperBound?.type?.let(::rewriteType)
    }

    private fun rewriteTypeParameter(p: KmTypeParameter) {
        p.upperBounds.forEach(::rewriteType)
    }

    private fun rewriteConstructor(c: KmConstructor) {
        c.valueParameters.forEach(::rewriteValueParameter)
        c.signature = c.signature?.let(::rewriteMethodSignature)
    }

    private fun rewriteFunction(f: KmFunction) {
        f.typeParameters.forEach(::rewriteTypeParameter)
        f.receiverParameterType?.let(::rewriteType)
        f.valueParameters.forEach(::rewriteValueParameter)
        rewriteType(f.returnType)
        f.signature = f.signature?.let(::rewriteMethodSignature)
    }

    private fun rewriteProperty(p: KmProperty) {
        p.typeParameters.forEach(::rewriteTypeParameter)
        p.receiverParameterType?.let(::rewriteType)
        rewriteType(p.returnType)
        p.setterParameter?.let(::rewriteValueParameter)
        // JVM signatures stored in metadata for reflective lookup. Without
        // rewriting these, kotlin-reflect would resolve property types to the
        // un-rewritten classes.
        p.fieldSignature = p.fieldSignature?.let {
            JvmFieldSignature(it.name, remapper.mapDesc(it.descriptor))
        }
        p.getterSignature = p.getterSignature?.let(::rewriteMethodSignature)
        p.setterSignature = p.setterSignature?.let(::rewriteMethodSignature)
        p.syntheticMethodForAnnotations = p.syntheticMethodForAnnotations?.let(::rewriteMethodSignature)
        p.syntheticMethodForDelegate = p.syntheticMethodForDelegate?.let(::rewriteMethodSignature)
    }

    private fun rewriteMethodSignature(s: JvmMethodSignature): JvmMethodSignature =
        JvmMethodSignature(s.name, remapper.mapMethodDesc(s.descriptor))

    private fun rewriteValueParameter(v: KmValueParameter) {
        rewriteType(v.type)
        v.varargElementType?.let(::rewriteType)
    }

    private fun rewriteTypeAlias(a: KmTypeAlias) {
        a.typeParameters.forEach(::rewriteTypeParameter)
        rewriteType(a.underlyingType)
        rewriteType(a.expandedType)
    }
}
