import com.vanniktech.maven.publish.MavenPublishBaseExtension

plugins {
    kotlin("multiplatform") version "2.5.0" apply false
    kotlin("plugin.serialization") version "2.5.0" apply false
    id("com.vanniktech.maven.publish") version "0.37.0" apply false
}

subprojects {
    group = "dev.gwunderlabs.workerkt"
    version = providers.gradleProperty("workerktVersion").get()

    pluginManager.withPlugin("com.vanniktech.maven.publish") {
        extensions.configure<MavenPublishBaseExtension> {
            // Uploads to Maven Central wait there until they are released by hand.
            publishToMavenCentral()
            // Local builds work without a key.
            if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()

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
                developers {
                    developer {
                        id = "swissonid"
                        name = "swissonid"
                        url = "https://github.com/swissonid"
                    }
                }
                scm {
                    url = "https://github.com/swissonid/worker-kt"
                    connection = "scm:git:https://github.com/swissonid/worker-kt.git"
                }
            }
        }
    }
}
