// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

package eu.buney.bytecoderelocator.android

import com.android.build.api.variant.Variant
import org.gradle.api.provider.MapProperty

/**
 * Configuration for the bytecode-relocator Android plugin.
 *
 * Typical usage in an Android library/application module:
 *
 *     bytecodeRelocator {
 *         forVariants { variant -> variant.flavorName == "shaded" }
 *         relocate("org.foo", "com.bar.foo")
 *     }
 *
 * - [forVariants] (optional) selects which variants the relocator runs on. The
 *   default is "every variant". A typical use is gating to one product flavor
 *   so other variants stay un-rewritten.
 * - [relocate] adds a package-prefix rewrite rule. Both arguments are
 *   dot-separated package names; you can pass them with or without a trailing
 *   dot. Multiple rules may be added; they are tried in insertion order on
 *   each class name and the first matching prefix wins.
 */
public abstract class RelocateExtension {

    /**
     * Internal-format mapping consumed directly by the relocate task: keys and
     * values are slash-separated, slash-terminated package prefixes (JVM
     * internal name form, e.g. `org/foo/`). Power users that want to compose
     * mappings programmatically can use this property directly; most callers
     * should use [relocate].
     */
    public abstract val rules: MapProperty<String, String>

    internal var variantPredicate: (Variant) -> Boolean = { true }
        private set

    /**
     * Add a package-prefix rewrite rule. Both arguments are dot-separated
     * package names. A trailing dot is optional and stripped. The rule
     * `relocate("org.foo", "com.bar.foo")` rewrites every class under
     * `org.foo.*` to `com.bar.foo.*`.
     */
    public fun relocate(fromPackage: String, toPackage: String) {
        rules.put(toSlashPrefix(fromPackage), toSlashPrefix(toPackage))
    }

    /**
     * Restrict the relocator to variants matching [predicate]. The default —
     * if [forVariants] is never called — is to apply to every variant the AGP
     * Artifact API surfaces.
     */
    public fun forVariants(predicate: (Variant) -> Boolean) {
        variantPredicate = predicate
    }

    private fun toSlashPrefix(pkg: String): String {
        require(!pkg.contains('/')) {
            "Use dot-separated package names (e.g. \"org.foo\"); got: $pkg"
        }
        val trimmed = pkg.trimEnd('.')
        require(trimmed.isNotEmpty()) {
            "Package name must be non-empty"
        }
        return trimmed.replace('.', '/') + "/"
    }
}
