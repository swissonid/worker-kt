plugins {
    id("dev.gwunderlab.workerkt")
}

kotlin {
    sourceSets {
        jsMain.dependencies {
            implementation("dev.gwunderlab.workerkt:worker-ktor:0.1.0-SNAPSHOT")
            implementation("io.ktor:ktor-serialization-kotlinx-json:3.6.3")
            implementation("io.ktor:ktor-server-auth:3.6.3")
            implementation("io.ktor:ktor-server-content-negotiation:3.6.3")
            implementation("io.ktor:ktor-server-status-pages:3.6.3")
            implementation("io.ktor:ktor-server-websockets:3.6.3")
        }
    }
}
