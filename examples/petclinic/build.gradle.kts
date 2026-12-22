import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("dev.gwunderlabs.workerkt")
}

kotlin {
    jvm {
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
        @OptIn(ExperimentalKotlinGradlePluginApi::class)
        binaries { executable { mainClass = "MainKt" } }
    }

    sourceSets {
        commonMain.dependencies {
            implementation("io.insert-koin:koin-ktor:4.2.2")
            implementation("io.ktor:ktor-serialization-kotlinx-json:3.6.3")
            implementation("io.ktor:ktor-server-content-negotiation:3.6.3")
            implementation("io.ktor:ktor-server-html-builder:3.6.3")
            implementation("io.ktor:ktor-server-status-pages:3.6.3")
        }
        jsMain.dependencies {
            implementation("dev.gwunderlabs.workerkt:worker-ktor:0.1.0-SNAPSHOT")
        }
        jvmMain.dependencies {
            implementation("io.ktor:ktor-server-netty:3.6.3")
            implementation("org.xerial:sqlite-jdbc:3.55.0.0")
            runtimeOnly("org.slf4j:slf4j-simple:2.0.20")
        }
    }
}

// The Worker gets these files from Cloudflare, the server from its resources.
tasks.named<ProcessResources>("jvmProcessResources") {
    from("public") { into("public") }
    from("migrations") { into("migrations") }
}
