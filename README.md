# bytecode-relocator

Gradle plugin and underlying library for rewriting JVM bytecode package
references **in lockstep with the matching `kotlin.Metadata` annotation
payload**, so that kotlin-reflect, kotlinx.serialization, and other
introspection-based tools keep working on the relocated classes.

Designed for the use case of namespace-isolating a forked Kotlin SDK:
the consumer's app already depends on the upstream `org.foo.*` artifact,
your fork ships as `com.bar.foo.*`, and the two coexist on the classpath
without collision.

## Why not use Shadow?

The Gradle [Shadow](https://github.com/GradleUp/shadow) plugin handles
JVM-level relocation (constant pool, descriptors, signatures) and, as
of 9.2.1 (Sept 2025), the per-module `META-INF/*.kotlin_module` files —
but does **not** rewrite the per-class `kotlin.Metadata` annotation's
`d1` (KmClass tree) or `d2` (JVM signatures) arrays. After Shadow
relocation, the `.class` bytecode points at the new package, but the
metadata still names the old one — kotlin-reflect resolves property
types against classes that don't exist at runtime, breaking subtly.

This project handles both layers, plus integrates with AGP's stable
Artifact API so it works against the AAR pipeline (which Shadow
explicitly stays out of).

## Modules

| Module | Coordinates | Purpose |
|---|---|---|
| `bytecode-relocator-core` | `eu.buney.bytecoderelocator:bytecode-relocator-core` | JVM library: `PackageRemapper`, `ClassRelocator`, `KmRewriter`. No Gradle dependency. |
| `bytecode-relocator-android` | `eu.buney.bytecoderelocator:bytecode-relocator-android` | Gradle plugin (`eu.buney.bytecoderelocator.android`). Wires the relocator into AGP variants. |

Published to Maven Central. If your consuming project's `pluginManagement.repositories` doesn't already include `mavenCentral()`, add it:

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        google()
    }
}
```

## Usage (Android library/application)

```kotlin
plugins {
    id("com.android.library")
    id("eu.buney.bytecoderelocator.android") version "0.1.0"
}

bytecodeRelocator {
    // Optional: gate the relocator to a subset of variants. Default: every variant.
    forVariants { variant -> variant.flavorName == "shaded" }

    // Add one or more package-prefix rewrite rules. Both arguments are
    // dot-separated package names; trailing dot is optional.
    relocate("org.foo", "com.bar.foo")
}
```

Source code in the variant compiles against the upstream
(`compileOnly("org.foo:foo:1.2.3")`); the runtime classpath supplies
the namespaced artifact (`implementation("com.bar:foo:1.2.3")`); the
relocator rewrites the matched variant's compiled bytecode +
`kotlin.Metadata` to bridge the two.

Relocation transforms `ScopedArtifact.CLASSES` — the variant's
per-module compiled output — so the rewritten bytecode feeds both the
AAR-bundling pipeline AND any downstream consumer that depends on this
project (rather than its published Maven artifact). Tests on the
matched variant see the rewritten signatures too, which is why their
source needs to align with the namespaced view; see the **Tests**
section below for the practical implication.

## Tests

Because the relocator transforms `ScopedArtifact.CLASSES`, the unit-
test compile classpath sees the rewritten main-module signatures.
A test source that imports `org.foo.*` won't link against a main
module whose signatures now expose `com.bar.foo.*` types.

The plugin doesn't try to rewrite test sources for you. Consumers have
three reasonable options:

1. Restrict the relocator to publish-relevant variants only via
   `forVariants { ... }` and rely on the unmatched variants' tests for
   logic coverage (they exercise the un-rewritten source against the
   upstream).
2. Disable unit tests on the matched variants explicitly:
   `androidComponents { beforeVariants(selector().withFlavor(...)) {
       it.enableUnitTest = false } }`.
3. Add a separate JVM-classpath smoke test that loads the published
   AAR plus the namespaced runtime, to catch relocation-introduced
   bugs the verifier can't see (kotlin-reflect, runtime resolution).

## Verification

For each variant the relocator runs on, a `verify<Variant>Relocation`
task is registered and auto-wired into `:check`. It scans the bundled
AAR (which contains the relocated `classes.jar`) for residuals of the
configured "from" prefix:

- **Errors (fail the build)** — slash-form prefix (`org/foo/`) in any
  `.class` file inside `classes.jar`. Catches missed bytecode references
  and any `kotlin.Metadata.d2` payload entry the relocator didn't rewrite.
- **Warnings (logged, do not fail)** — dot-form prefix (`org.foo.`)
  in `.class` bytes (string literals like `Class.forName("org.foo.X")`),
  `AndroidManifest.xml`, `proguard.txt`, `consumer-proguard.txt`, and
  `R.txt`. These scopes are outside what bytecode relocation can reach;
  the warning surfaces them so you can decide whether to address them
  in source or extend the relocator's scope.

## Limitations

- Mapping is per-package-prefix. Inner classes are handled implicitly
  (their internal name starts with the outer's prefix) but renaming
  individual classes without renaming their package is not supported.
- `Class.forName("org.foo.X")` and other reflection on string-encoded
  class names is **not** rewritten. ASM's `Remapper.mapValue` skips
  raw `String` LDC constants by design. Audit your codebase or rewrite
  manually.
- Context receivers (KEEP-259) are not handled — the metadata API for
  them was deprecated when context receivers were superseded by context
  parameters and the replacement API hasn't stabilised.
- A class compiled with a Kotlin newer than this plugin's
  `kotlin-metadata-jvm` is passed through with its metadata untouched,
  which means that one class's metadata will desync from the rewritten
  bytecode. Bumping the plugin's `kotlin-metadata-jvm` dependency to
  match resolves it. Currently pinned to Kotlin 2.3.20.

## License

Mozilla Public License 2.0. See [LICENSE](LICENSE).
