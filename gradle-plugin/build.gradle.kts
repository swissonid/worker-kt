import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.5.0"
    `java-gradle-plugin`
    `maven-publish`
}

group = "dev.gwunderlabs.workerkt"
version = Properties()
    .apply { file("../gradle.properties").inputStream().use(::load) }
    .getProperty("workerktVersion")

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    implementation("org.jetbrains.kotlin:kotlin-serialization:2.5.0")
}

kotlin.compilerOptions.jvmTarget = JvmTarget.JVM_17
tasks.compileJava { options.release = 17 }

tasks.processResources {
    val properties = mapOf("version" to project.version)
    inputs.properties(properties)
    filesMatching("**/plugin.properties") { expand(properties) }
}

gradlePlugin {
    plugins.create("workerkt") {
        id = "dev.gwunderlabs.workerkt"
        implementationClass = "dev.gwunderlabs.workerkt.gradle.WorkerPlugin"
        displayName = "worker-kt"
        description = "Builds Cloudflare Workers written in Kotlin"
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name = "worker-kt Gradle plugin"
            description = "Builds Cloudflare Workers written in Kotlin"
            url = "https://github.com/swissonid/worker-kt"
            licenses {
                license {
                    name = "Apache-2.0"
                    url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                }
            }
            scm { url = "https://github.com/swissonid/worker-kt" }
        }
    }
}
