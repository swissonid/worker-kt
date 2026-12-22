plugins {
    kotlin("multiplatform") version "2.5.0" apply false
    kotlin("plugin.serialization") version "2.5.0" apply false
}

subprojects {
    group = "dev.gwunderlabs.workerkt"
    version = providers.gradleProperty("workerktVersion").get()
}
