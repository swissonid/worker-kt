package dev.gwunderlabs.workerkt

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.serializer

@JsName("WebSocket")
public external class JsWebSocket

/** Something that happened on a [WebSocket]. */
public sealed interface WebSocketEvent

public sealed interface WebSocketMessage : WebSocketEvent {
    public data class Text(val text: String) : WebSocketMessage {
        /** Decodes the message as JSON. */
        public inline fun <reified T> json(): T = WorkerJson.decodeFromString(serializer<T>(), text)
    }

    public class Binary(public val bytes: ByteArray) : WebSocketMessage

    public companion object {
        internal fun fromJs(data: dynamic): WebSocketMessage {
            val text = data.unsafeCast<Any>() as? String
            return if (text != null) Text(text) else Binary(jsToByteArray(data))
        }
    }
}

public data class WebSocketClose(val code: Int, val reason: String, val wasClean: Boolean) : WebSocketEvent

/** One end of a WebSocket connection. */
public class WebSocket(public val raw: JsWebSocket) {
    /** Starts handling the connection in this Worker. Call [events] first, so that none are missed. */
    public fun accept() { raw.asDynamic().accept() }

    public fun send(text: String) { raw.asDynamic().send(text) }
    public fun send(bytes: ByteArray) { raw.asDynamic().send(bytes.toUint8Array()) }
    public inline fun <reified T> sendJson(value: T): Unit = send(WorkerJson.encodeToString(serializer<T>(), value))

    public fun close(code: Int = 1000, reason: String = "") { raw.asDynamic().close(code, reason) }

    /**
     * The messages from the other end, up to and including the [WebSocketClose]. Listens from the moment
     * this is called and can be collected once. A connection error is thrown to the collector.
     */
    public fun events(): Flow<WebSocketEvent> {
        val socket = raw.asDynamic()
        socket.binaryType = "arraybuffer"
        val events = Channel<WebSocketEvent>(Channel.UNLIMITED)
        val onMessage = { event: dynamic -> events.trySend(WebSocketMessage.fromJs(event.data)); Unit }
        val onClose = { event: dynamic ->
            val reason = event.reason.unsafeCast<String?>().orEmpty()
            events.trySend(WebSocketClose(event.code.unsafeCast<Int>(), reason, event.wasClean.unsafeCast<Boolean>()))
            events.close()
            Unit
        }
        val onError = { event: dynamic -> events.close(jsToThrowable(event.error ?: event.message)); Unit }
        socket.addEventListener("message", onMessage)
        socket.addEventListener("close", onClose)
        socket.addEventListener("error", onError)
        return events.receiveAsFlow().onCompletion {
            socket.removeEventListener("message", onMessage)
            socket.removeEventListener("close", onClose)
            socket.removeEventListener("error", onError)
        }
    }

    /** Attaches [value] to a socket of a Durable Object, so that it survives eviction. Up to 16 KiB. */
    public inline fun <reified T> serializeAttachment(value: T): Unit = attach(encodeJs(serializer<T>(), value))

    /** The value attached with [serializeAttachment], or null. */
    public inline fun <reified T : Any> deserializeAttachment(): T? = attachment(serializer<T>())

    @PublishedApi
    internal fun attach(value: dynamic) { raw.asDynamic().serializeAttachment(value) }

    @PublishedApi
    internal fun <T : Any> attachment(deserializer: DeserializationStrategy<T>): T? {
        val value = raw.asDynamic().deserializeAttachment()
        return if (value == null) null else decodeJs(deserializer, value)
    }

    override fun equals(other: Any?): Boolean = other is WebSocket && raw === other.raw
    override fun hashCode(): Int = raw.hashCode()
}

/** The two ends of a new connection: one to return with [Response.webSocket], one to keep. */
public class WebSocketPair {
    private val pair: dynamic = JsWebSocketPair()
    public val client: WebSocket = WebSocket(pair["0"].unsafeCast<JsWebSocket>())
    public val server: WebSocket = WebSocket(pair["1"].unsafeCast<JsWebSocket>())

    public operator fun component1(): WebSocket = client
    public operator fun component2(): WebSocket = server
}

@JsName("WebSocketPair")
private external class JsWebSocketPair

/** Connects to the WebSocket server at [url], which may start with `ws`, `wss`, `http` or `https`. */
public suspend fun connectWebSocket(url: String, vararg protocols: String): WebSocket {
    val headers = headersOf("upgrade" to "websocket")
    if (protocols.isNotEmpty()) headers.set("sec-websocket-protocol", protocols.joinToString(","))
    // WebSockets are opened with an ordinary request, so ws:// becomes http:// and wss:// becomes https://.
    val response = fetch(url.replaceFirst(Regex("^ws", RegexOption.IGNORE_CASE), "http"), headers = headers)
    return response.webSocket ?: error("$url did not accept the WebSocket: it answered with ${response.status}.")
}

internal fun jsToThrowable(error: dynamic): Throwable =
    error.unsafeCast<Any?>() as? Throwable ?: RuntimeException(error.unsafeCast<Any?>().toString())
