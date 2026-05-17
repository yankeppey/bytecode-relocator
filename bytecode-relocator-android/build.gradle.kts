plugins {
    `kotlin-dsl`
    `java-gradle-plugin`
    alias(libs.plugins.vanniktechMavenPublish)
}

group = "eu.buney.bytecoderelocator"
version = libs.versions.bytecode.relocator.get()

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

dependencies {
    api(project(":bytecode-relocator-core"))

    // AGP — needed for the androidComponents Artifact API. compileOnly: AGP is
    // supplied at apply time by the consumer project (which also applies
    // com.android.library), so it doesn't ship as a transitive runtime dep.
    // Pinned at the lowest version exposing the API surface used here so the
    // plugin can be applied to projects on a wide range of AGP versions.
    compileOnly(libs.android.gradle.plugin)
}

gradlePlugin {
    plugins {
        create("bytecodeRelocatorAndroid") {
            id = "eu.buney.bytecoderelocator.android"
            implementationClass = "eu.buney.bytecoderelocator.android.RelocatePlugin"
            displayName = "Bytecode Relocator (Android)"
            description = "Rewrites JVM bytecode + Kotlin metadata package references in an Android library variant's compiled output."
        }
    }
}

mavenPublishing {
    publishToMavenCentral()
    signAllPublications()

    coordinates(group.toString(), "bytecode-relocator-android", version.toString())

    pom {
        name = "Bytecode Relocator — Android"
        description =
            "Gradle plugin: rewrites JVM bytecode + Kotlin metadata package references in an " +
                "Android library variant's compiled output. Wires into AGP's stable Artifact API."
        inceptionYear = "2026"
        url = "https://github.com/yankeppey/bytecode-relocator"
        licenses {
            license {
                name = "Mozilla Public License, Version 2.0"
                url = "https://www.mozilla.org/en-US/MPL/2.0/"
                distribution = "repo"
            }
        }
        developers {
            developer {
                id = "yankeppey"
                name = "Andrei Buneyeu"
                email = "yankeppey@gmail.com"
                url = "https://buney.eu"
            }
        }
        scm {
            url = "https://github.com/yankeppey/bytecode-relocator/"
            connection = "scm:git:git://github.com/yankeppey/bytecode-relocator.git"
            developerConnection = "scm:git:ssh://git@github.com/yankeppey/bytecode-relocator.git"
        }
    }
}
