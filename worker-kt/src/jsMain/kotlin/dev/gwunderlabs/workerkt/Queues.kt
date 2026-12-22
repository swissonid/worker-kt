package dev.gwunderlabs.workerkt

import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer

public enum class QueueContentType(internal val value: String) { JSON("json"), TEXT("text"), BYTES("bytes"), V8("v8") }

/** Sends messages to a [queue](https://developers.cloudflare.com/queues/). */
public class Queue internal constructor(private val raw: dynamic) {
    /** Sends [message] as JSON. It is delivered after [delay] at the earliest. */
    public suspend inline fun <reified T> send(message: T, delay: Duration? = null): Unit =
        sendRaw(encodeJs(serializer<T>(), message), QueueContentType.JSON, delay)

    /** Sends up to 100 [messages] as JSON. */
    public suspend inline fun <reified T> sendBatch(messages: List<T>, delay: Duration? = null): Unit =
        sendBatch(messages.map { OutgoingMessage.json(it) }, delay)

    /** Sends up to 100 [messages], for which [delay] is the default. */
    @JsName("sendMessages")
    public suspend fun sendBatch(messages: List<OutgoingMessage>, delay: Duration? = null) {
        val batch = messages.map {
            jsObject("body" to it.body, "contentType" to it.contentType.value, "delaySeconds" to it.delay?.toSeconds())
        }
        awaitJs<dynamic>(raw.sendBatch(batch.toTypedArray(), jsObject("delaySeconds" to delay?.toSeconds())))
    }

    /** Sends a JavaScript value: a string for `TEXT`, or anything structured clone supports for `V8`. */
    public suspend fun sendRaw(message: Any?, contentType: QueueContentType, delay: Duration? = null) {
        val options = jsObject("contentType" to contentType.value, "delaySeconds" to delay?.toSeconds())
        awaitJs<dynamic>(raw.send(message, options))
    }

    public suspend fun sendText(message: String, delay: Duration? = null): Unit =
        sendRaw(message, QueueContentType.TEXT, delay)

    public suspend fun sendBytes(message: ByteArray, delay: Duration? = null): Unit =
        sendRaw(message.toUint8Array(), QueueContentType.BYTES, delay)

    public suspend fun metrics(): QueueMetrics {
        val metrics = awaitJs<dynamic>(raw.metrics())
        val oldest = metrics.oldestMessageTimestamp
        return QueueMetrics(
            backlogCount = metrics.backlogCount.unsafeCast<Double>().toLong(),
            backlogBytes = metrics.backlogBytes.unsafeCast<Double>().toLong(),
            oldestMessageTimestamp = if (oldest == null) null else jsDateToInstant(oldest),
        )
    }
}

/** A message for [Queue.sendBatch] with options of its own. */
public class OutgoingMessage private constructor(
    internal val body: Any?,
    internal val contentType: QueueContentType,
    internal val delay: Duration?,
) {
    public companion object {
        public inline fun <reified T> json(message: T, delay: Duration? = null): OutgoingMessage =
            raw(encodeJs(serializer<T>(), message), QueueContentType.JSON, delay)

        public fun text(message: String, delay: Duration? = null): OutgoingMessage =
            raw(message, QueueContentType.TEXT, delay)

        public fun raw(message: Any?, contentType: QueueContentType, delay: Duration? = null): OutgoingMessage =
            OutgoingMessage(message, contentType, delay)
    }
}

public data class QueueMetrics(
    val backlogCount: Long,
    val backlogBytes: Long,
    val oldestMessageTimestamp: Instant?,
)

/** A batch as the runtime delivers it. [WorkerEntrypoint.queue] receives it like this; see [typed]. */
public external interface JsMessageBatch

public inline fun <reified T> JsMessageBatch.typed(): MessageBatch<T> = MessageBatch(this, serializer<T>())

/** Messages delivered by a queue. Those not retried are acknowledged when the handler returns. */
public class MessageBatch<T> @PublishedApi internal constructor(batch: JsMessageBatch, serializer: KSerializer<T>) {
    private val raw: dynamic = batch

    /** The name of the queue. */
    public val queue: String get() = raw.queue.unsafeCast<String>()

    public val messages: List<Message<T>> =
        raw.messages.unsafeCast<Array<dynamic>>().map { Message(it, serializer) }

    public fun ackAll() { raw.ackAll() }
    public fun retryAll(delay: Duration? = null) { raw.retryAll(jsObject("delaySeconds" to delay?.toSeconds())) }
}

public class Message<T> internal constructor(private val raw: dynamic, private val serializer: KSerializer<T>) {
    public val id: String get() = raw.id.unsafeCast<String>()
    public val timestamp: Instant get() = jsDateToInstant(raw.timestamp)

    /** How often the message has been delivered, starting at 1. */
    public val attempts: Int get() = raw.attempts.unsafeCast<Int>()

    /** The decoded message. Throws if it does not match [T]. */
    public val body: T by lazy { decodeJs(serializer, raw.body) }

    /** The JavaScript value that was sent. */
    public val rawBody: Any? get() = raw.body.unsafeCast<Any?>()

    /** Keeps the message from being redelivered, even if the handler fails later. */
    public fun ack() { raw.ack() }

    /** Redelivers the message after [delay], even if the handler succeeds. */
    public fun retry(delay: Duration? = null) { raw.retry(jsObject("delaySeconds" to delay?.toSeconds())) }
}

private fun Duration.toSeconds(): Int = inWholeSeconds.toInt()
