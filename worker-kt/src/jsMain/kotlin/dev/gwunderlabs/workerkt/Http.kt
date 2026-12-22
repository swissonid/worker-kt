package dev.gwunderlabs.workerkt

import kotlin.js.Promise
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.serializer

@JsName("Request")
public external class JsRequest(input: Any, init: dynamic = definedExternally)

@JsName("Response")
public external class JsResponse(body: Any?, init: dynamic = definedExternally)

public external class URL(url: String, base: String = definedExternally) {
    public val href: String
    public val protocol: String
    public val host: String
    public val hostname: String
    public val port: String
    public val pathname: String
    public val search: String
    public val searchParams: URLSearchParams
}

public external class URLSearchParams {
    public fun get(name: String): String?
    public fun getAll(name: String): Array<String>
    public fun has(name: String): Boolean
}

public external class Headers() {
    /** The value of the header, with repeated headers joined by a comma. */
    public fun get(name: String): String?
    public fun has(name: String): Boolean
    public fun set(name: String, value: String)
    public fun append(name: String, value: String)
    public fun delete(name: String)
    public fun getSetCookie(): Array<String>
}

public fun headersOf(vararg headers: Pair<String, String>): Headers =
    Headers().apply { headers.forEach { (name, value) -> append(name, value) } }

/** All headers in order. Each `set-cookie` header is an entry of its own. */
public fun Headers.entries(): List<Pair<String, String>> = buildList {
    this@entries.asDynamic().forEach { value: String, name: String -> add(name to value) }
}

/** Thrown from a handler to answer the request with [status] and a JSON `{"error": message}` body. */
public class HttpException(
    public val status: Int,
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/** The body of a request, a response, or a value stored in KV or R2. */
public class Body private constructor(internal val raw: Any?, internal val contentType: String? = null) {
    public companion object {
        public val Empty: Body = Body(null)

        public fun text(text: String, contentType: String = "text/plain; charset=utf-8"): Body =
            Body(text, contentType)

        public inline fun <reified T> json(value: T): Body =
            text(WorkerJson.encodeToString(serializer<T>(), value), "application/json")

        public fun bytes(bytes: ByteArray, contentType: String? = null): Body =
            Body(bytes.toUint8Array(), contentType)

        public fun stream(stream: ReadableStream, contentType: String? = null): Body = Body(stream, contentType)

        public fun stream(chunks: Flow<ByteArray>, contentType: String? = null): Body =
            Body(chunks.asReadableStream(), contentType)

        public fun form(form: FormData): Body = Body(form.raw)
    }
}

/** What requests and responses have in common. The body can be read once. */
public abstract class HttpMessage internal constructor(message: Any) {
    private val message: dynamic = message

    public val headers: Headers get() = message.headers.unsafeCast<Headers>()

    public val bodyUsed: Boolean get() = message.bodyUsed.unsafeCast<Boolean>()

    /** The body as a stream, or null if there is none. */
    public val body: ReadableStream? get() = message.body.unsafeCast<ReadableStream?>()

    public suspend fun text(): String = awaitJs(message.text())

    public suspend fun bytes(): ByteArray = jsToByteArray(awaitJs<dynamic>(message.arrayBuffer()))

    public suspend fun formData(): FormData = FormData(awaitJs(message.formData()))
}

public enum class Redirect(internal val value: String) { FOLLOW("follow"), MANUAL("manual"), ERROR("error") }

public enum class CacheMode(internal val value: String) {
    NO_STORE("no-store"), NO_CACHE("no-cache"), RELOAD("reload")
}

/** An HTTP request: one the Worker received, or one to [send]. */
public class Request(public val raw: JsRequest) : HttpMessage(raw) {
    public constructor(
        url: String,
        method: String = "GET",
        headers: Headers? = null,
        body: Body = Body.Empty,
        redirect: Redirect? = null,
        cache: CacheMode? = null,
        signal: AbortSignal? = null,
        cf: CfProperties? = null,
    ) : this(JsRequest(url, requestInit(method, headers, body, redirect, cache, signal, cf)))

    public val method: String get() = raw.asDynamic().method.unsafeCast<String>()
    public val url: URL by lazy { URL(raw.asDynamic().url.unsafeCast<String>()) }
    public val path: String get() = url.pathname

    /** Fires when the client disconnects. */
    public val signal: AbortSignal get() = raw.asDynamic().signal.unsafeCast<AbortSignal>()

    /** What Cloudflare knows about the request, or null for requests the Worker created. */
    public val cf: Cf? by lazy { raw.asDynamic().cf.unsafeCast<Any?>()?.let(::Cf) }

    /** The first query parameter called [name], or null. */
    public fun query(name: String): String? = url.searchParams.get(name)

    /** Decodes the query string into the properties of [T]. A mismatch is answered with 400. */
    public inline fun <reified T> query(): T = decodeQuery(serializer<T>())

    /** Decodes the body as JSON. A body that does not match [T] is answered with 400. */
    public suspend inline fun <reified T> json(): T = decodeBody(serializer<T>())

    /** A copy with a body that can be read independently. Fails once the body has been read. */
    public fun clone(): Request = Request(raw.asDynamic().clone().unsafeCast<JsRequest>())

    /** This request with [headers] and [url] replaced, for proxying. */
    public fun copy(url: String = this.url.href, headers: Headers? = null): Request =
        Request(JsRequest(JsRequest(url, raw), jsObject("headers" to headers)))

    @PublishedApi
    internal suspend fun <T> decodeBody(deserializer: DeserializationStrategy<T>): T {
        val body = text()
        return decodeOrBadRequest("JSON body") { WorkerJson.decodeFromString(deserializer, body) }
    }

    @PublishedApi
    internal fun <T> decodeQuery(deserializer: DeserializationStrategy<T>): T {
        val type = deserializer.descriptor
        val values = (0 until type.elementsCount).mapNotNull { index ->
            val name = type.getElementName(index)
            val all = url.searchParams.getAll(name).map(::JsonPrimitive)
            when {
                all.isEmpty() -> null
                type.getElementDescriptor(index).kind == StructureKind.LIST -> name to JsonArray(all)
                else -> name to all.first()
            }
        }
        return decodeOrBadRequest("query") { QueryJson.decodeFromJsonElement(deserializer, JsonObject(values.toMap())) }
    }

    private fun <T> decodeOrBadRequest(what: String, decode: () -> T): T = try {
        decode()
    } catch (e: SerializationException) {
        throw HttpException(400, "Invalid $what: ${e.message?.lineSequence()?.first()}", e)
    }
}

private val QueryJson = Json { isLenient = true }

/** An HTTP response: one to answer with, or one received from [send]. */
public class Response(public val raw: JsResponse) : HttpMessage(raw) {
    public constructor(
        body: Body = Body.Empty,
        status: Int = 200,
        headers: Headers? = null,
        webSocket: WebSocket? = null,
        /** Whether the body is already encoded as the `content-encoding` header says. */
        bodyIsEncoded: Boolean = false,
        /** Cloudflare-specific details, readable with [Response.cf]. */
        cf: JsonElement? = null,
    ) : this(
        JsResponse(
            body.raw,
            jsObject(
                "status" to status,
                "headers" to withContentType(headers, body.contentType),
                "webSocket" to webSocket?.raw,
                "encodeBody" to if (bodyIsEncoded) "manual" else null,
                "cf" to cf?.toJs(),
            ),
        ),
    )

    public val status: Int get() = raw.asDynamic().status.unsafeCast<Int>()

    /** Whether the status is 2xx. */
    public val ok: Boolean get() = raw.asDynamic().ok.unsafeCast<Boolean>()

    /** The server's side of an accepted WebSocket upgrade. */
    public val webSocket: WebSocket? get() = raw.asDynamic().webSocket.unsafeCast<JsWebSocket?>()?.let(::WebSocket)

    public suspend inline fun <reified T> json(): T = WorkerJson.decodeFromString(serializer<T>(), text())

    /** The details Cloudflare attached to the response, or null. */
    public inline fun <reified T : Any> cf(): T? = decodeCf(serializer<T>())

    /** A copy with a body that can be read independently. Fails once the body has been read. */
    public fun clone(): Response = Response(raw.asDynamic().clone().unsafeCast<JsResponse>())

    public fun withHeader(name: String, value: String): Response = withMutableHeaders { set(name, value) }

    /** Adds a `set-cookie` header, keeping the ones already there. */
    public fun withCookie(cookie: String): Response = withMutableHeaders { append("set-cookie", cookie) }

    public fun withStatus(status: Int): Response = Response(
        JsResponse(
            body,
            jsObject("status" to status, "headers" to headers, "webSocket" to raw.asDynamic().webSocket),
        ),
    )

    /** Adds the headers that let browsers on other origins read the response to [request]. */
    public fun withCors(cors: Cors, request: Request): Response =
        withMutableHeaders { cors.applyTo(this, request.headers.get("origin")) }

    // The headers of responses from fetch() or the cache are immutable, so those have to be copied.
    private fun withMutableHeaders(change: Headers.() -> Unit): Response = try {
        apply { headers.change() }
    } catch (_: Throwable) {
        Response(JsResponse(body, raw)).apply { headers.change() }
    }

    @PublishedApi
    internal fun <T : Any> decodeCf(deserializer: DeserializationStrategy<T>): T? {
        val cf = raw.asDynamic().cf
        return if (cf == null) null else decodeJs(deserializer, cf)
    }

    public companion object {
        public fun text(text: String, status: Int = 200): Response = Response(Body.text(text), status)

        public fun html(html: String, status: Int = 200): Response =
            Response(Body.text(html, "text/html; charset=utf-8"), status)

        public inline fun <reified T> json(value: T, status: Int = 200): Response = Response(Body.json(value), status)

        public fun bytes(bytes: ByteArray, status: Int = 200, contentType: String? = null): Response =
            Response(Body.bytes(bytes, contentType), status)

        public fun stream(stream: ReadableStream, status: Int = 200, contentType: String? = null): Response =
            Response(Body.stream(stream, contentType), status)

        public fun stream(chunks: Flow<ByteArray>, status: Int = 200, contentType: String? = null): Response =
            Response(Body.stream(chunks, contentType), status)

        public fun empty(status: Int = 204): Response = Response(status = status)

        public fun redirect(url: String, status: Int = 302): Response =
            Response(status = status, headers = headersOf("location" to url))

        /** Accepts a WebSocket upgrade, giving the [client] end of a [WebSocketPair] to the client. */
        public fun webSocket(client: WebSocket): Response = Response(status = 101, webSocket = client)

        /** A JSON `{"error": message}` response. */
        public fun error(message: String, status: Int): Response = json(mapOf("error" to message), status)
    }
}

/**
 * Sends this request over the internet. Cancelling the coroutine aborts it, so `withTimeout` works.
 */
public suspend fun Request.send(signal: AbortSignal? = null): Response =
    abortable(signal) { jsFetch(raw, jsObject("signal" to it)) }

/** Requests [url] over the internet. See [Request.send]. */
public suspend fun fetch(
    url: String,
    method: String = "GET",
    headers: Headers? = null,
    body: Body = Body.Empty,
    redirect: Redirect? = null,
    cache: CacheMode? = null,
    signal: AbortSignal? = null,
    cf: CfProperties? = null,
): Response = abortable(signal) { jsFetch(url, requestInit(method, headers, body, redirect, cache, it, cf)) }

@JsName("fetch")
private external fun jsFetch(input: Any, init: dynamic): Promise<JsResponse>

private suspend fun abortable(signal: AbortSignal?, fetch: (AbortSignal) -> Promise<JsResponse>): Response {
    val controller = AbortController()
    val combined = if (signal == null) controller.signal else AbortSignal.any(arrayOf(signal, controller.signal))
    return try {
        Response(awaitJs<JsResponse>(fetch(combined)))
    } catch (e: CancellationException) {
        controller.abort(e)
        throw e
    }
}

internal fun requestInit(
    method: String,
    headers: Headers?,
    body: Body,
    redirect: Redirect?,
    cache: CacheMode?,
    signal: AbortSignal?,
    cf: CfProperties?,
): dynamic = jsObject(
    "method" to method,
    "headers" to withContentType(headers, body.contentType),
    "body" to body.raw,
    "redirect" to redirect?.value,
    "cache" to cache?.value,
    "signal" to signal,
    "cf" to cf?.let { encodeJsWithoutNulls(CfProperties.serializer(), it) },
)

private fun withContentType(headers: Headers?, contentType: String?): Headers? = when {
    contentType == null || headers?.has("content-type") == true -> headers
    else -> headersOf(*headers?.entries().orEmpty().toTypedArray(), "content-type" to contentType)
}

public external class AbortSignal {
    public val aborted: Boolean
    public val reason: Any?

    public companion object {
        public fun abort(reason: Any? = definedExternally): AbortSignal
        public fun timeout(milliseconds: Int): AbortSignal
        public fun any(signals: Array<AbortSignal>): AbortSignal
    }
}

public external class AbortController {
    public val signal: AbortSignal
    public fun abort(reason: Any? = definedExternally)
}

/** Which other origins browsers may use a response from. */
public class Cors(
    /** The allowed origins, or `*` for any. */
    private val origins: List<String> = listOf("*"),
    private val methods: List<String> = emptyList(),
    private val allowedHeaders: List<String> = emptyList(),
    private val exposedHeaders: List<String> = emptyList(),
    private val credentials: Boolean = false,
    private val maxAge: kotlin.time.Duration? = null,
) {
    init {
        require(!credentials || "*" !in origins) { "Browsers do not allow credentials with the origin '*'." }
    }

    internal fun applyTo(headers: Headers, origin: String?) {
        if ("*" in origins) {
            headers.set("access-control-allow-origin", "*")
        } else {
            // Only one origin can be named, so the response depends on who asks.
            headers.append("vary", "origin")
            if (origin !in origins) return
            headers.set("access-control-allow-origin", origin!!)
        }
        if (credentials) headers.set("access-control-allow-credentials", "true")
        maxAge?.let { headers.set("access-control-max-age", it.inWholeSeconds.toString()) }
        headers.setList("access-control-allow-methods", methods)
        headers.setList("access-control-allow-headers", allowedHeaders)
        headers.setList("access-control-expose-headers", exposedHeaders)
    }

    private fun Headers.setList(name: String, values: List<String>) {
        if (values.isNotEmpty()) set(name, values.joinToString(", "))
    }
}
