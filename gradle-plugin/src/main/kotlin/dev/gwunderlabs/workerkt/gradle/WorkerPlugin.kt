package dev.gwunderlabs.workerkt.gradle

import java.util.Properties
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.Sync
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinMultiplatformPluginWrapper
import org.jetbrains.kotlin.gradle.targets.js.dsl.KotlinJsTargetDsl
import org.jetbrains.kotlinx.serialization.gradle.SerializationGradleSubplugin

/**
 * Builds a Cloudflare Worker from `src/jsMain/kotlin`.
 *
 * Applies and configures Kotlin/JS and serialization, adds the worker-kt library, and registers
 * `buildWorker`, which writes the Worker to `build/worker`, with `index.mjs` as its entry point.
 */
class WorkerPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.apply(KotlinMultiplatformPluginWrapper::class.java)
        project.pluginManager.apply(SerializationGradleSubplugin::class.java)

        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        // Kotlin compiles all modules of a build into folders with their names, so they have to differ.
        val moduleName = "worker" + project.path.trimEnd(':').replace(':', '-')
        kotlin.js { configureWorker(moduleName) }
        kotlin.sourceSets.getByName("jsMain").dependencies {
            implementation("dev.gwunderlabs.workerkt:worker-kt:$version")
        }

        val compiled = project.tasks.named("jsProductionExecutableCompileSync")
        val entryPoint = project.resources.text.fromString(resource("index.mjs").readText().replace("worker.mjs", "$moduleName.mjs"))
        project.tasks.register("buildWorker", Sync::class.java) { task ->
            task.group = "build"
            task.description = "Builds the Worker into build/worker."
            task.from(compiled)
            task.from(entryPoint) { spec -> spec.rename { "index.mjs" } }
            task.into(project.layout.buildDirectory.dir("worker"))
        }
    }

    private fun KotlinJsTargetDsl.configureWorker(moduleName: String) {
        nodejs()
        useEsModules()
        binaries.executable()
        outputModuleName.set(moduleName)
        compilerOptions {
            target.set("es2015")
            // Exporting is how a Worker declares its handlers, so it needs no opt-in per file.
            optIn.add("kotlin.js.ExperimentalJsExport")
            // Exported classes may use Kotlin types that only their Kotlin callers see.
            freeCompilerArgs.add("-Xwarning-level=NON_EXPORTABLE_TYPE:disabled")
        }
    }

    private companion object {
        fun resource(name: String) = checkNotNull(WorkerPlugin::class.java.getResource(name)) { "Missing $name" }

        val version: String = Properties()
            .apply { resource("plugin.properties").openStream().use(::load) }
            .getProperty("version")
    }
}
