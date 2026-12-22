package dev.gwunderlabs.workerkt

import dev.gwunderlabs.workerkt.runtime.jsConnect
import dev.gwunderlabs.workerkt.runtime.jsHandleAsNodeConnection

public enum class SecureTransport(internal val value: String) {
    /** Plain TCP. */
    OFF("off"),

    /** TLS from the start. */
    ON("on"),

    /** Plain TCP until [Socket.startTls]. */
    STARTTLS("starttls"),
}

public data class SocketOptions(
    val secureTransport: SecureTransport = SecureTransport.OFF,
    /** Whether the socket stays writable after the other end has finished sending. */
    val allowHalfOpen: Boolean = false,
) {
    internal fun toJs(): dynamic =
        jsObject("secureTransport" to secureTransport.value, "allowHalfOpen" to allowHalfOpen)
}

public data class SocketInfo(val remoteAddress: String?, val localAddress: String?)

/** Opens a TCP connection. Failures show in [Socket.opened] and when reading or writing. */
public fun connect(hostname: String, port: Int, options: SocketOptions = SocketOptions()): Socket =
    Socket(jsConnect(jsObject("hostname" to hostname, "port" to port), options.toJs()))

/** What TCP and UDP sockets have in common. */
public abstract class BaseSocket internal constructor(internal val raw: dynamic) {
    // Acquired on first use, so that the streams stay free for whoever uses them directly.
    private var reader: dynamic = null
    private var writer: dynamic = null

    /** Waits for the connection to be established. Throws if that fails. */
    public suspend fun opened(): SocketInfo {
        val info = awaitJs<dynamic>(raw.opened)
        return SocketInfo(info.remoteAddress.unsafeCast<String?>(), info.localAddress.unsafeCast<String?>())
    }

    /** Waits for the connection to be closed. Throws if it breaks. */
    public suspend fun closed() { awaitJs<Unit>(raw.closed) }

    public suspend fun close() { awaitJs<Unit>(raw.close()) }

    internal suspend fun readChunk(): dynamic {
        if (reader == null) reader = raw.readable.getReader()
        val result = awaitJs<dynamic>(reader.read())
        return if (result.done.unsafeCast<Boolean>()) null else result.value
    }

    internal suspend fun writeChunk(chunk: Any) { awaitJs<Unit>(writer().write(chunk)) }

    internal suspend fun closeWriter() { awaitJs<Unit>(writer().close()) }

    internal fun releaseStreams() {
        reader?.releaseLock()
        writer?.releaseLock()
    }

    private fun writer(): dynamic {
        if (writer == null) writer = raw.writable.getWriter()
        return writer
    }
}

/** Runs [block] with this socket and closes it afterwards. */
public suspend inline fun <S : BaseSocket, T> S.use(block: (S) -> T): T = try {
    block(this)
} finally {
    close()
}

/** A TCP connection. */
public class Socket internal constructor(raw: dynamic) : BaseSocket(raw) {
    /** Everything the other end sends. Do not combine with [read]. */
    public val readable: ReadableStream get() = raw.readable.unsafeCast<ReadableStream>()

    /** The next bytes, or null at the end. */
    public suspend fun read(): ByteArray? {
        val chunk = readChunk()
        return if (chunk == null) null else jsToByteArray(chunk)
    }

    public suspend fun write(bytes: ByteArray): Unit = writeChunk(bytes.toUint8Array())

    public suspend fun write(text: String): Unit = write(text.encodeToByteArray())

    /** Tells the other end that nothing more will be sent. */
    public suspend fun finish(): Unit = closeWriter()

    /**
     * Hands the connection to the `node:net` server of this Worker that listens on the port it came in on,
     * and waits until it closes. Needs the compatibility flag `nodejs_compat`.
     */
    public suspend fun handleAsNodeConnection() { awaitJs<Unit>(jsHandleAsNodeConnection(raw)) }

    /** Upgrades to TLS and returns the socket to use from now on. Needs [SecureTransport.STARTTLS]. */
    public fun startTls(): Socket {
        releaseStreams()
        return Socket(raw.startTls())
    }
}

/** An association with a UDP peer. */
public class UdpSocket internal constructor(raw: dynamic) : BaseSocket(raw) {
    /** The next datagram, or null at the end. */
    public suspend fun receive(): ByteArray? {
        val datagram = readChunk()
        return if (datagram == null) null else jsToByteArray(datagram.data ?: datagram)
    }

    public suspend fun send(data: ByteArray): Unit = writeChunk(datagram(data.toUint8Array()))

    // UDP is experimental: some versions of the runtime wrap the bytes in a Datagram, others do not.
    private fun datagram(data: Uint8Array): Any {
        val type = js("globalThis").Datagram
        return if (type == undefined) data else js("Reflect").construct(type, arrayOf(data)).unsafeCast<Any>()
    }
}
