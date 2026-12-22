package dev.gwunderlab.workerkt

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

@JsModule("cloudflare:sockets")
@JsName("connect")
private external fun jsConnect(address: dynamic, options: dynamic): dynamic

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
        return if (datagram == null) null else jsToByteArray(datagram.data)
    }

    public suspend fun send(data: ByteArray): Unit = writeChunk(Datagram(data.toUint8Array()))
}

private external class Datagram(data: Uint8Array)
