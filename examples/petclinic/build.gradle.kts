plugins {
    id("dev.gwunderlabs.workerkt")
}

kotlin {
    sourceSets {
        jsMain.dependencies {
            implementation("dev.gwunderlabs.workerkt:worker-ktor:0.1.0-SNAPSHOT")
            implementation("io.ktor:ktor-serialization-kotlinx-json:3.6.3")
            implementation("io.ktor:ktor-server-content-negotiation:3.6.3")
            implementation("io.ktor:ktor-server-html-builder:3.6.3")
            implementation("io.ktor:ktor-server-status-pages:3.6.3")
            implementation("io.insert-koin:koin-ktor:4.2.2")
        }
    }
}
