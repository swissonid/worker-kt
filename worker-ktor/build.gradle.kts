plugins {
    kotlin("multiplatform")
    id("com.vanniktech.maven.publish")
}

description = "Run Ktor applications on Cloudflare Workers"

kotlin {
    explicitApi()

    js {
        nodejs()
        useEsModules()
        compilerOptions { target = "es2015" }
    }

    sourceSets {
        jsMain.dependencies {
            api(project(":worker-kt"))
            api("io.ktor:ktor-server-core:3.6.3")
            implementation("io.ktor:ktor-websockets:3.6.3")
        }
    }
}
