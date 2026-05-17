rootProject.name = "bytecode-relocator"

dependencyResolutionManagement {
    @Suppress("UnstableApiUsage")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

include(
    ":bytecode-relocator-core",
    ":bytecode-relocator-android",
)
