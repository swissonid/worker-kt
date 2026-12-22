rootProject.name = "examples"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
    // Outside this repository, the plugin and the library come from a Maven repository instead.
    includeBuild("../gradle-plugin")
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

includeBuild("..")

include(":d1-rest", ":ktor", ":petclinic")

// Not an example, but it also has to use the plugin and the library like any other Worker.
include(":integration-test")
project(":integration-test").projectDir = file("../integration-test")

// The Kotlin twin of the Worker that workers-rs is tested with. See parity-test/run.sh.
include(":parity-test")
project(":parity-test").projectDir = file("../parity-test")
