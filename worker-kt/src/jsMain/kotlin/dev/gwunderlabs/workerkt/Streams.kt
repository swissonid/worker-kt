package dev.gwunderlabs.workerkt

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** A JavaScript stream of bytes. Passing one on, for example to a [Response], never buffers it. */
public external class ReadableStream {
    public val locked: Boolean
}

/** The chunks of this stream. The stream can be collected once; stopping early cancels it. */
public fun ReadableStream.asFlow(): Flow<ByteArray> = flow {
    val reader = this@asFlow.asDynamic().getReader()
    var finished = false
    try {
        while (true) {
            val result = awaitJs<dynamic>(reader.read())
            if (result.done.unsafeCast<Boolean>()) break
            emit(chunkToBytes(result.value))
        }
        finished = true
    } finally {
        if (!finished) reader.cancel().catch { _: dynamic -> }
        reader.releaseLock()
    }
}

/** Reads the whole stream into memory. */
public suspend fun ReadableStream.bytes(): ByteArray =
    jsToByteArray(awaitJs<dynamic>(JsResponse(this).asDynamic().arrayBuffer()))

/** Reads the whole stream into memory as UTF-8. */
public suspend fun ReadableStream.text(): String = awaitJs(JsResponse(this).asDynamic().text())

/** Splits the stream in two that can be read independently. */
public fun ReadableStream.tee(): Pair<ReadableStream, ReadableStream> {
    val branches = asDynamic().tee()
    return branches[0].unsafeCast<ReadableStream>() to branches[1].unsafeCast<ReadableStream>()
}

/** A stream of the chunks this flow emits. It is collected as fast as the stream is read. */
public fun Flow<ByteArray>.asReadableStream(): ReadableStream =
    pipeThrough(IdentityTransformStream())

/**
 * Like [asReadableStream], for flows that emit exactly [length] bytes in total. A response with such a
 * body has a `content-length`, which R2 also requires for uploads.
 */
public fun Flow<ByteArray>.asReadableStream(length: Long): ReadableStream =
    pipeThrough(FixedLengthStream(length.toDouble()))

private external class IdentityTransformStream

private external class FixedLengthStream(length: Double)

private fun chunkToBytes(chunk: dynamic): ByteArray =
    if (jsTypeOf(chunk.unsafeCast<Any?>()) == "string") chunk.unsafeCast<String>().encodeToByteArray()
    else jsToByteArray(chunk)

// The runtime owns the lifetime of the stream: when its reader goes away, writing fails and this ends.
@OptIn(DelicateCoroutinesApi::class)
private fun Flow<ByteArray>.pipeThrough(transform: dynamic): ReadableStream {
    val writer = transform.writable.getWriter()
    // Failures surface through write() and the reading side; without this they would also be unhandled.
    writer.closed.catch { _: dynamic -> }
    GlobalScope.launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
        try {
            collect { awaitJs<Unit>(writer.write(it.toUint8Array())) }
            awaitJs<Unit>(writer.close())
        } catch (e: Throwable) {
            writer.abort(e).catch { _: dynamic -> }
        }
    }
    return transform.readable.unsafeCast<ReadableStream>()
}
