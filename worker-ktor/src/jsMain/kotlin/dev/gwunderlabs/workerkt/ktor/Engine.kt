package dev.gwunderlabs.workerkt.ktor

import dev.gwunderlabs.workerkt.Body
import dev.gwunderlabs.workerkt.Request
import dev.gwunderlabs.workerkt.Response
import dev.gwunderlabs.workerkt.WebSocketPair
import dev.gwunderlabs.workerkt.asFlow
import dev.gwunderlabs.workerkt.asReadableStream
import dev.gwunderlabs.workerkt.entries
import io.ktor.events.Events
import io.ktor.http.Headers
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.RequestConnectionPoint
import io.ktor.http.content.OutgoingContent
import io.ktor.http.parseQueryString
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationEnvironment
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.ApplicationEngineFactory
import io.ktor.server.engine.BaseApplicationCall
import io.ktor.server.engine.BaseApplicationEngine
import io.ktor.server.engine.BaseApplicationRequest
import io.ktor.server.engine.BaseApplicationResponse
import io.ktor.server.request.RequestCookies
import io.ktor.server.response.ResponseHeaders
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Does not listen anywhere: [KtorHandler] feeds the requests into the pipeline. */
internal class WorkerEngine(environment: ApplicationEnvironment, monitor: Events, developmentMode: Boolean) :
    BaseApplicationEngine(environment, monitor, developmentMode) {
    init {
        resolvedConnectorsDeferred.complete(emptyList())
    }

    override fun start(wait: Boolean): ApplicationEngine = this
    override suspend fun startSuspend(wait: Boolean): ApplicationEngine = this
    override fun stop(gracePeriodMillis: Long, timeoutMillis: Long) {}

    companion object : ApplicationEngineFactory<WorkerEngine, ApplicationEngine.Configuration> {
        override fun configuration(configure: ApplicationEngine.Configuration.() -> Unit) =
            ApplicationEngine.Configuration().apply(configure)

        override fun create(
            environment: ApplicationEnvironment,
            monitor: Events,
            developmentMode: Boolean,
            configuration: ApplicationEngine.Configuration,
            applicationProvider: () -> Application,
        ) = WorkerEngine(environment, monitor, developmentMode)
    }
}

internal class WorkerCall(
    application: Application,
    request: Request,
    response: CompletableDeferred<Response>,
    override val coroutineContext: CoroutineContext,
) : BaseApplicationCall(application), CoroutineScope {
    override val request = WorkerRequest(this, request)
    override val response = WorkerResponse(this, response)

    init {
        putResponseAttribute()
    }
}

internal class WorkerRequest(call: WorkerCall, private val raw: Request) : BaseApplicationRequest(call) {
    // Lazy, because a body that is being read has to be cancelled if the application loses interest.
    @OptIn(DelicateCoroutinesApi::class)
    private val body = lazy {
        val stream = raw.body ?: return@lazy ByteReadChannel.Empty
        GlobalScope.writer(Dispatchers.Unconfined) {
            stream.asFlow().collect {
                channel.writeFully(it)
                channel.flush()
            }
        }.channel
    }

    override val engineReceiveChannel: ByteReadChannel get() = body.value

    override val engineHeaders: Headers =
        Headers.build { raw.headers.entries().forEach { (name, value) -> append(name, value) } }

    override val rawQueryParameters: Parameters by lazy { parseQueryString(query, decode = false) }
    override val queryParameters: Parameters by lazy { parseQueryString(query) }
    override val cookies: RequestCookies = RequestCookies(this)

    override val local: RequestConnectionPoint = object : RequestConnectionPoint {
        override val scheme get() = raw.url.protocol.removeSuffix(":")
        override val version get() = raw.cf?.httpProtocol ?: "HTTP/1.1"
        override val uri get() = raw.path + raw.url.search
        override val method = HttpMethod.parse(raw.method)

        @Deprecated("Use localPort or serverPort instead", level = DeprecationLevel.ERROR)
        override val port get() = serverPort

        @Deprecated("Use localHost or serverHost instead", level = DeprecationLevel.ERROR)
        override val host get() = serverHost
        override val localPort get() = serverPort
        override val serverPort get() = raw.url.port.toIntOrNull() ?: if (scheme == "https") 443 else 80
        override val localHost get() = serverHost
        override val serverHost get() = raw.url.hostname
        override val localAddress get() = serverHost

        // Cloudflare sets this header itself, so clients cannot forge it.
        override val remoteAddress get() = raw.headers.get("cf-connecting-ip") ?: "unknown"
        override val remoteHost get() = remoteAddress
        override val remotePort get() = 0
    }

    private val query get() = raw.url.search.removePrefix("?")

    fun close() {
        if (body.isInitialized()) body.value.cancel()
    }
}

internal class WorkerResponse(
    private val workerCall: WorkerCall,
    private val response: CompletableDeferred<Response>,
) : BaseApplicationResponse(workerCall) {
    private var statusCode = HttpStatusCode.OK
    private val sentHeaders = HeadersBuilder()

    override val headers: ResponseHeaders = object : ResponseHeaders() {
        override fun engineAppendHeader(name: String, value: String) = sentHeaders.append(name, value)
        override fun getEngineHeaderNames(): List<String> = sentHeaders.names().toList()
        override fun getEngineHeaderValues(name: String): List<String> = sentHeaders.getAll(name).orEmpty()
    }

    override fun setStatus(statusCode: HttpStatusCode) {
        this.statusCode = statusCode
    }

    override suspend fun respondNoContent(content: OutgoingContent.NoContent) = finish()

    override suspend fun respondFromBytes(bytes: ByteArray) = send(Body.bytes(bytes))

    // Ktor would run this on Dispatchers.Default, which mixes up the I/O of concurrent requests.
    override suspend fun respondWriteChannelContent(content: OutgoingContent.WriteChannelContent) {
        val channel = responseChannel()
        try {
            content.writeTo(channel)
            channel.flushAndClose()
        } catch (e: Throwable) {
            channel.cancel(e)
            throw e
        }
    }

    override suspend fun responseChannel(): ByteWriteChannel {
        val channel = ByteChannel()
        val length = headers[HttpHeaders.ContentLength]?.toLong()
        val chunks = channel.asFlow()
        send(Body.stream(if (length == null) chunks.asReadableStream() else chunks.asReadableStream(length)))
        return channel
    }

    override suspend fun respondUpgrade(upgrade: OutgoingContent.ProtocolUpgrade) {
        val (client, server) = WebSocketPair()
        val events = server.events()
        server.accept()
        response.complete(Response(status = 101, headers = workerHeaders(), webSocket = client))
        bridgeWebSocket(upgrade, server, events, workerCall.coroutineContext)
    }

    /** Sends the response without a body, unless it has already been sent. */
    fun finish() = send(Body.Empty)

    private fun send(body: Body) {
        if (response.isCompleted) return
        val encoded = headers[HttpHeaders.ContentEncoding] != null
        response.complete(Response(body, statusCode.value, workerHeaders(), bodyIsEncoded = encoded))
    }

    private fun workerHeaders() = dev.gwunderlabs.workerkt.Headers().also { headers ->
        sentHeaders.entries().forEach { (name, values) ->
            if (name.lowercase() !in RUNTIME_HEADERS) values.forEach { headers.append(name, it) }
        }
    }

    private companion object {
        /** Describe the connection, which is the runtime's business. */
        val RUNTIME_HEADERS = setOf("connection", "transfer-encoding", "upgrade", "sec-websocket-accept")
    }
}

private fun ByteReadChannel.asFlow(): Flow<ByteArray> = flow {
    val buffer = ByteArray(16 * 1024)
    try {
        while (true) {
            val count = readAvailable(buffer)
            if (count == -1) break
            if (count > 0) emit(buffer.copyOf(count))
        }
    } catch (e: Throwable) {
        // Lets the application know that nobody is reading anymore.
        cancel(e)
        throw e
    }
}
