// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

package eu.buney.bytecoderelocator.core

import org.objectweb.asm.commons.Remapper

/**
 * ASM [Remapper] that rewrites JVM internal class names by package prefix.
 *
 * Mapping keys/values are slash-separated package prefixes:
 * `"org/foo/" -> "shaded/org/foo/"`.
 *
 * Inputs to [map] are JVM internal names (slashes between packages, `$` between
 * outer/nested classes). Inner classes are handled implicitly because their
 * internal name starts with the outer class's name and therefore the outer's
 * package prefix.
 *
 * The remapper also serves the kotlin-metadata-jvm classifier name format,
 * which uses the same slash-separated package form (with `.` as the
 * outer/nested separator instead of `$`).
 */
public class PackageRemapper(private val mapping: Map<String, String>) : Remapper() {

    /**
     * Convenience constructor for callers with a single rule.
     */
    public constructor(from: String, to: String) : this(mapOf(from to to))

    public override fun map(internalName: String): String {
        for ((from, to) in mapping) {
            if (internalName.startsWith(from)) {
                return to + internalName.substring(from.length)
            }
        }
        return internalName
    }

    /**
     * Remap a kotlin-metadata-jvm classifier name.
     *
     * The package-prefix matching is identical to JVM internal names, so [map]
     * does the work; this method exists for documentation purposes when the
     * caller is inside a Kotlin metadata code path.
     */
    public fun mapKmName(name: String): String = map(name)
}
