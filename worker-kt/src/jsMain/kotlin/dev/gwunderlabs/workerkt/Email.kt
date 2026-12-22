package dev.gwunderlabs.workerkt

import dev.gwunderlabs.workerkt.runtime.JsEmailMessage

public data class EmailAddress(val email: String, val name: String? = null) {
    internal fun toJs(): Any = if (name == null) email else jsObject("email" to email, "name" to name).unsafeCast<Any>()
}

public class EmailAttachment private constructor(internal val raw: Any) {
    /** An attachment, or, with a [contentId], an image the HTML refers to as `cid:<contentId>`. */
    public constructor(filename: String, type: String, content: ByteArray, contentId: String? = null) : this(
        jsObject(
            "filename" to filename,
            "type" to type,
            "content" to content.toUint8Array(),
            "contentId" to contentId,
            "disposition" to if (contentId == null) "attachment" else "inline",
        ).unsafeCast<Any>(),
    )
}

/** An email to send. It needs [text], [html] or both. */
public data class Email(
    val from: EmailAddress,
    val to: List<EmailAddress>,
    val subject: String,
    val text: String? = null,
    val html: String? = null,
    val cc: List<EmailAddress> = emptyList(),
    val bcc: List<EmailAddress> = emptyList(),
    val replyTo: EmailAddress? = null,
    val headers: Map<String, String> = emptyMap(),
    val attachments: List<EmailAttachment> = emptyList(),
) {
    public constructor(from: String, to: String, subject: String, text: String? = null, html: String? = null) :
        this(EmailAddress(from), listOf(EmailAddress(to)), subject, text, html)

    internal fun toJs(): dynamic = jsObject(
        "from" to from.toJs(),
        "to" to addresses(to),
        "cc" to addresses(cc),
        "bcc" to addresses(bcc),
        "replyTo" to replyTo?.toJs(),
        "subject" to subject,
        "text" to text,
        "html" to html,
        "headers" to if (headers.isEmpty()) null else headers.toJsObject(),
        "attachments" to if (attachments.isEmpty()) null else attachments.map { it.raw }.toTypedArray(),
    )

    private fun addresses(list: List<EmailAddress>): Any? =
        if (list.isEmpty()) null else list.map { it.toJs() }.toTypedArray()
}

/** Sends emails to verified addresses, or to anyone with Email Sending. */
public class EmailSender internal constructor(private val raw: dynamic) {
    /** Sends [email] and returns its message id. */
    public suspend fun send(email: Email): String = messageId(awaitJs<dynamic>(raw.send(email.toJs())))

    /** Sends a complete MIME message, as a library for composing them produces. */
    public suspend fun sendMime(from: String, to: String, message: String): String =
        messageId(awaitJs<dynamic>(raw.send(JsEmailMessage(from, to, message))))

    /** Sends a complete MIME message without holding it in memory. */
    public suspend fun sendMime(from: String, to: String, message: ReadableStream): String =
        messageId(awaitJs<dynamic>(raw.send(JsEmailMessage(from, to, message))))
}

/** An email that Email Routing delivered to the Worker. */
public class IncomingEmail internal constructor(private val raw: dynamic) {
    /** The envelope's sender. */
    public val from: String get() = raw.from.unsafeCast<String>()

    /** The envelope's recipient. */
    public val to: String get() = raw.to.unsafeCast<String>()
    public val headers: Headers get() = raw.headers.unsafeCast<Headers>()

    /** The complete MIME message. Can be read once. */
    public val stream: ReadableStream get() = raw.raw.unsafeCast<ReadableStream>()

    /** The size of the message in bytes. */
    public val size: Long get() = raw.rawSize.unsafeCast<Double>().toLong()

    public suspend fun bytes(): ByteArray = stream.bytes()

    /** Rejects the message with a permanent SMTP error. */
    public fun reject(reason: String) { raw.setReject(reason) }

    /** Forwards the message to a verified address, with additional `X-` [headers]. */
    public suspend fun forward(to: String, headers: Headers? = null) {
        awaitJs<dynamic>(raw.forward(to, headers ?: undefined))
    }

    /** Replies to the sender with a complete MIME message, which has to refer to this one's id. */
    public suspend fun replyMime(from: String, message: String) {
        awaitJs<dynamic>(raw.reply(JsEmailMessage(from, this.from, message)))
    }

    /** Replies to the sender. */
    public suspend fun reply(from: EmailAddress, subject: String, text: String? = null, html: String? = null) {
        val reply = jsObject("from" to from.toJs(), "subject" to subject, "text" to text, "html" to html)
        awaitJs<dynamic>(raw.reply(reply))
    }
}

private fun messageId(result: dynamic): String = result?.messageId.unsafeCast<String?>().orEmpty()
