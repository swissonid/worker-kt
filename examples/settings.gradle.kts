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

include(":d1-rest", ":ktor")

// Not an example, but it also has to use the plugin and the library like any other Worker.
include(":integration-test")
project(":integration-test").projectDir = file("../integration-test")
