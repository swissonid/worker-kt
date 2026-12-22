plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.vanniktech.maven.publish")
}

description = "Write Cloudflare Workers in Kotlin"

kotlin {
    explicitApi()

    js {
        nodejs()
        useEsModules()
        compilerOptions { target = "es2015" }
    }

    sourceSets {
        jsMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
        }
    }
}
