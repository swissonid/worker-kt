package dev.gwunderlabs.workerkt.ktor

import dev.gwunderlabs.workerkt.Context
import dev.gwunderlabs.workerkt.Env
import dev.gwunderlabs.workerkt.ExportedHandler
import dev.gwunderlabs.workerkt.Request
import dev.gwunderlabs.workerkt.Response
import dev.gwunderlabs.workerkt.WorkerBuilder
import dev.gwunderlabs.workerkt.waitUntil
import dev.gwunderlabs.workerkt.worker
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.serverConfig
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.embeddedServer
import io.ktor.util.AttributeKey
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers

/**
 * Creates a Worker that answers requests with a [Ktor](https://ktor.io) application:
 *
 * ```
 * @JsExport.Default
 * fun app() = ktor {
 *     routing {
 *         get("/") { call.respondText("Hello from Ktor") }
 *     }
 * }
 * ```
 *
 * [module] runs once, on the first request.
 */
public fun ktor(module: Application.() -> Unit): ExportedHandler = worker { ktor(module) }

/** Answers requests with a Ktor application, next to the Worker's other handlers. */
public fun WorkerBuilder.ktor(module: Application.() -> Unit) {
    fetch(KtorHandler(module)::handle)
}

/** The bindings of the Worker, for use while the application is set up. */
public val Application.env: Env get() = attributes[ScopeKey].env

/** The bindings of the Worker. */
public val ApplicationCall.env: Env get() = attributes[ScopeKey].env

/** The lifetime of the request, for work that continues after the response. */
public val ApplicationCall.workerContext: Context get() = attributes[ScopeKey].ctx!!

/** The request as the Worker received it, for example for its `cf` properties. Ktor reads its body. */
public val ApplicationCall.workerRequest: Request get() = attributes[ScopeKey].request!!

private class WorkerScope(val env: Env, val ctx: Context?, val request: Request?)

private val ScopeKey = AttributeKey<WorkerScope>("WorkerScope")

/** A Ktor application that answers Worker requests, for example those of a Durable Object. */
public class KtorHandler(private val module: Application.() -> Unit) {
    private var server: EmbeddedServer<WorkerEngine, ApplicationEngine.Configuration>? = null

    public suspend fun handle(request: Request, env: Env, ctx: Context): Response {
        val server = server ?: start(env).also { server = it }
        val response = CompletableDeferred<Response>()
        // Ktor continues after the response has started, to stream it and to run the rest of the pipeline.
        ctx.waitUntil {
            val call = WorkerCall(server.application, request, response, coroutineContext)
            call.attributes.put(ScopeKey, WorkerScope(env, ctx, request))
            try {
                server.engine.pipeline.execute(call, Unit)
                call.response.finish()
            } catch (e: Throwable) {
                if (!response.completeExceptionally(e)) throw e
            } finally {
                call.request.close()
            }
        }
        return response.await()
    }

    private fun start(env: Env): EmbeddedServer<WorkerEngine, ApplicationEngine.Configuration> {
        val config = serverConfig(applicationEnvironment()) {
            parentCoroutineContext = Dispatchers.Unconfined
            module { module() }
        }
        val server = embeddedServer(WorkerEngine, config)
        server.application.attributes.put(ScopeKey, WorkerScope(env, null, null))

        // Starting must not suspend: another request would then have to wait for this one's I/O, which the
        // runtime forbids.
        var result: Result<*>? = null
        suspend { server.startSuspend(wait = false) }
            .startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
        checkNotNull(result) { "A Ktor plugin suspended while the application started." }.exceptionOrNull()?.let { throw it }
        return server
    }
}
