plugins {
    kotlin("multiplatform")
    `maven-publish`
}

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
