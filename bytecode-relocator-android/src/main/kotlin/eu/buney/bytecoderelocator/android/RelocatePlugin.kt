// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

package eu.buney.bytecoderelocator.android

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.create
import org.gradle.kotlin.dsl.register
import java.util.Locale

/**
 * Applies bytecode package relocation to Android library variants.
 *
 * Per matching variant, registers two tasks wired into AGP's stable Artifact API:
 *
 * 1. [RelocateClassesTask] — transforms [ScopedArtifact.CLASSES]: consumes the
 *    variant's per-module compiled classes (dirs + project JARs) and produces a
 *    single relocated JAR. The transformed artifact feeds both the AAR-bundling
 *    pipeline and any downstream consumer that depends on this project (rather
 *    than its published Maven artifact). Tests on this variant therefore see the
 *    relocated signatures too — see the README for the implication on test source.
 *
 * 2. [VerifyRelocationTask] — scans the bundled AAR for any residual references
 *    to the "from" prefixes. Auto-wired into the `check` lifecycle so
 *    `./gradlew check` exercises it. The scan target is the final AAR, which
 *    contains the relocated `classes.jar` regardless of which artifact tier the
 *    relocator transformed.
 *
 * Configure via the `bytecodeRelocator` extension — see [RelocateExtension].
 */
public class RelocatePlugin : Plugin<Project> {

    public override fun apply(project: Project) {
        val extension = project.extensions.create<RelocateExtension>(EXTENSION_NAME)

        // Defer all AGP-API access until the AGP plugin is itself applied. Without
        // the deferral, Gradle's plugin-decoration step would try to load AGP
        // classes during plugin instantiation and fail when AGP isn't yet on the
        // classloader.
        project.pluginManager.withPlugin(ANDROID_LIBRARY_ID) { wireRelocator(project, extension) }
    }

    private fun wireRelocator(project: Project, extension: RelocateExtension) {
        // findByType with a raw Class<*> walks the subtype hierarchy, so it
        // matches LibraryAndroidComponentsExtension. Using the parametrized
        // getByType<AndroidComponentsExtension<*, *, *>> would do a captured-
        // type lookup that doesn't match the concrete subtype AGP registers.
        val androidComponents = project.extensions
            .findByType(AndroidComponentsExtension::class.java)
            ?: error("AGP plugin must be applied before bytecode-relocator-android")

        androidComponents.onVariants { variant ->
            if (!extension.variantPredicate(variant)) return@onVariants

            val capName = variant.name.capitalizedAscii()

            val relocateTask = project.tasks.register<RelocateClassesTask>("relocate${capName}Classes") {
                rules.set(extension.rules)
                description =
                    "Rewrites package references in ${variant.name} bytecode + Kotlin metadata " +
                        "according to the bytecodeRelocator extension's rules."
                group = TASK_GROUP
            }

            variant.artifacts
                .forScope(ScopedArtifacts.Scope.PROJECT)
                .use(relocateTask)
                .toTransform(
                    ScopedArtifact.CLASSES,
                    RelocateClassesTask::inputJars,
                    RelocateClassesTask::inputDirs,
                    RelocateClassesTask::output,
                )

            val verifyTask = project.tasks.register<VerifyRelocationTask>("verify${capName}Relocation") {
                rules.set(extension.rules)
                inputAar.set(variant.artifacts.get(SingleArtifact.AAR))
                description =
                    "Scans the bundled ${variant.name} AAR for any residual references to " +
                        "the relocator's 'from' prefixes."
                group = TASK_GROUP
            }

            // Auto-wire the verifier into Gradle's check lifecycle — `./gradlew check`
            // runs it for every matching variant, so a broken AAR fails CI by default.
            project.tasks.matching { it.name == CHECK_TASK }.configureEach {
                dependsOn(verifyTask)
            }
        }
    }

    private fun String.capitalizedAscii(): String =
        replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }

    public companion object {
        public const val EXTENSION_NAME: String = "bytecodeRelocator"
        private const val ANDROID_LIBRARY_ID = "com.android.library"
        private const val TASK_GROUP = "relocation"
        private const val CHECK_TASK = "check"
    }
}
