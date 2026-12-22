package dev.gwunderlabs.workerkt

import dev.gwunderlabs.workerkt.runtime.JsWorkerEntrypoint
import kotlin.js.Promise
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer

/** The lifetime of the current invocation. */
public external interface Context

/** Runs [block] without delaying the response, keeping the invocation alive until it completes. */
public fun Context.waitUntil(block: suspend CoroutineScope.() -> Unit) {
    asDynamic().waitUntil(eventPromise(block))
}

/** Sends the request on to the origin if the Worker fails with an uncaught exception. */
public fun Context.passThroughOnException() {
    asDynamic().passThroughOnException()
}

/** The `props` configured on the service binding this Worker was called through. */
public inline fun <reified T> Context.props(): T = decodeJs(serializer<T>(), asDynamic().props)

/** The object the runtime expects as the default export. Create one with [worker] or [routes]. */
public external interface ExportedHandler

@DslMarker
public annotation class WorkerDsl

/** Declares which events a Worker handles. */
@WorkerDsl
public class WorkerBuilder internal constructor() {
    internal val handler: dynamic = js("({})")
    private val connectHandlers = mutableMapOf<String, suspend (dynamic, Env, Context) -> Unit>()

    /** Whether to answer uncaught exceptions with their message, instead of a generic one. */
    public var exposeErrors: Boolean = false

    public fun fetch(handle: suspend (Request, Env, Context) -> Response) {
        handler.fetch = { request: JsRequest, env: Env, ctx: Context ->
            respond(exposeErrors) { handle(Request(request), env, ctx) }
        }
    }

    /** Handles requests with the routes declared in [block]. */
    public fun routes(block: Router.() -> Unit): Unit = fetch(Router().apply(block)::handle)

    /** Handles the cron triggers of the wrangler configuration. */
    public fun scheduled(handle: suspend (ScheduledEvent, Env, Context) -> Unit) {
        handler.scheduled = { event: dynamic, env: Env, ctx: Context ->
            eventPromise { handle(ScheduledEvent(event), env, ctx) }
        }
    }

    /** Consumes messages from a queue. An exception retries all that were not acknowledged. */
    public inline fun <reified T> queue(noinline handle: suspend (MessageBatch<T>, Env, Context) -> Unit): Unit =
        queue(serializer<T>(), handle)

    @PublishedApi
    internal fun <T> queue(serializer: KSerializer<T>, handle: suspend (MessageBatch<T>, Env, Context) -> Unit) {
        handler.queue = { batch: JsMessageBatch, env: Env, ctx: Context ->
            eventPromise { handle(MessageBatch(batch, serializer), env, ctx) }
        }
    }

    /** Receives emails through Email Routing. */
    public fun email(handle: suspend (IncomingEmail, Env, Context) -> Unit) {
        handler.email = { message: dynamic, env: Env, ctx: Context ->
            eventPromise { handle(IncomingEmail(message), env, ctx) }
        }
    }

    /** Accepts TCP connections. The socket closes when [handle] returns. */
    public fun connect(handle: suspend (Socket, Env, Context) -> Unit) {
        onConnect("tcp") { socket, env, ctx -> handle(Socket(socket), env, ctx) }
    }

    /** Accepts UDP datagrams, one socket per peer. The socket closes when [handle] returns. */
    public fun connectUdp(handle: suspend (UdpSocket, Env, Context) -> Unit) {
        onConnect("udp") { socket, env, ctx -> handle(UdpSocket(socket), env, ctx) }
    }

    /** The runtime has a single event for both protocols. */
    private fun onConnect(protocol: String, handle: suspend (dynamic, Env, Context) -> Unit) {
        connectHandlers[protocol] = handle
        handler.connect = { socket: dynamic, env: Env, ctx: Context ->
            eventPromise {
                val actual = socket.protocol.unsafeCast<String?>() ?: "tcp"
                val handleActual = connectHandlers[actual] ?: error("The Worker does not handle $actual connections.")
                handleActual(socket, env, ctx)
            }
        }
    }
}

/**
 * Creates a Worker. Export a function returning it as the module's default:
 *
 * ```
 * @JsExport.Default
 * fun app() = worker {
 *     fetch { request, env, ctx -> Response.text("Hello from Kotlin") }
 *     scheduled { event, env, ctx -> println(event.cron) }
 * }
 * ```
 *
 * The function runs once when the Worker starts, before the first event. The runtime allows no I/O then.
 */
public fun worker(block: WorkerBuilder.() -> Unit): ExportedHandler =
    WorkerBuilder().apply(block).handler.unsafeCast<ExportedHandler>()

/** Creates a Worker that only answers requests, with the routes declared in [block]. */
public fun routes(block: Router.() -> Unit): ExportedHandler = worker { routes(block) }

/**
 * A class-based entrypoint. Its public methods can be called from other Workers over RPC.
 *
 * ```
 * @JsExport
 * class Calculator(ctx: Context, env: Env) : WorkerEntrypoint(ctx, env) {
 *     fun add(a: Int, b: Int) = a + b
 * }
 * ```
 *
 * Callers bind to it by class name, using `entrypoint` in their service binding, or get it by default if
 * it is annotated with [JsExport.Default]. Methods may be `suspend`; see [workerScope] if they
 * start coroutines. Parameters and results have to be types JavaScript knows: numbers other than
 * [Long], strings, booleans, arrays and external interfaces.
 */
public abstract class WorkerEntrypoint(
    protected val ctx: Context,
    protected val env: Env,
) : JsWorkerEntrypoint(ctx, env) {
    public open suspend fun fetch(request: Request): Response = notImplemented("fetch")
    public open suspend fun scheduled(event: ScheduledEvent): Unit = notImplemented("scheduled")
    public open suspend fun queue(batch: JsMessageBatch): Unit = notImplemented("queue")
    public open suspend fun email(message: IncomingEmail): Unit = notImplemented("email")
    public open suspend fun connect(socket: Socket): Unit = notImplemented("connect")

    // What the runtime calls.

    @JsName("fetch")
    internal fun jsFetch(request: JsRequest): Promise<JsResponse> = respond { fetch(Request(request)) }

    @JsName("scheduled")
    internal fun jsScheduled(event: dynamic): Promise<dynamic> = eventPromise { scheduled(ScheduledEvent(event)) }

    @JsName("queue")
    internal fun jsQueue(batch: JsMessageBatch): Promise<dynamic> = eventPromise { queue(batch) }

    @JsName("email")
    internal fun jsEmail(message: dynamic): Promise<dynamic> = eventPromise { email(IncomingEmail(message)) }

    @JsName("connect")
    internal fun jsConnect(socket: dynamic): Promise<dynamic> = eventPromise { connect(Socket(socket)) }
}

internal fun Any.notImplemented(handler: String): Nothing =
    throw UnsupportedOperationException("${this::class.simpleName} does not implement $handler().")

/** Turns the outcome of [handle] into a response. Unexpected exceptions are logged. */
internal fun respond(exposeErrors: Boolean = false, handle: suspend () -> Response): Promise<JsResponse> =
    workerPromise {
        try {
            handle()
        } catch (e: HttpException) {
            Response.error(e.message, e.status)
        } catch (e: Throwable) {
            console.error(e)
            Response.error(if (exposeErrors) e.message ?: e.toString() else "Internal Server Error", 500)
        }.raw
    }

/** A cron trigger. */
public class ScheduledEvent internal constructor(private val raw: dynamic) {
    /** The cron expression that triggered the event. */
    public val cron: String get() = raw.cron.unsafeCast<String>()

    /** When the event was due, which may be slightly before now. */
    public val scheduledTime: kotlin.time.Instant
        get() = kotlin.time.Instant.fromEpochMilliseconds(raw.scheduledTime.unsafeCast<Double>().toLong())

    /** Prevents the event from being retried if the handler fails. */
    public fun noRetry() { raw.noRetry() }
}
