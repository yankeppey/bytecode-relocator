plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
    alias(libs.plugins.vanniktechMavenPublish)
}

group = "eu.buney.bytecoderelocator"
version = libs.versions.bytecode.relocator.get()

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
    withSourcesJar()
}

dependencies {
    api(libs.asm)
    api(libs.asm.commons)
    api(libs.kotlin.metadata.jvm)
}

mavenPublishing {
    publishToMavenCentral()
    signAllPublications()

    coordinates(group.toString(), "bytecode-relocator-core", version.toString())

    pom {
        name = "Bytecode Relocator — Core"
        description =
            "JVM bytecode + Kotlin metadata package relocation. " +
                "Generic library: rewrites JVM internal class names in compiled .class bytes " +
                "and the kotlin.Metadata annotation payload (KmClass tree + JVM signatures), " +
                "so kotlin-reflect stays in sync with the rewritten bytecode."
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
