plugins {
    kotlin("multiplatform") version "2.5.0" apply false
    kotlin("plugin.serialization") version "2.5.0" apply false
}

subprojects {
    group = "dev.gwunderlabs.workerkt"
    version = providers.gradleProperty("workerktVersion").get()

    pluginManager.withPlugin("maven-publish") {
        extensions.configure<PublishingExtension> {
            publications.withType<MavenPublication>().configureEach {
                pom {
                    name = project.name
                    description = provider { project.description }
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
    }
}
