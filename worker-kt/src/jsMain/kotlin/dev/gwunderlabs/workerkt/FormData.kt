package dev.gwunderlabs.workerkt

import kotlin.time.Instant

/** The value of a form entry: a [Field] or a [File]. */
public sealed interface FormEntry {
    public class Field(public val value: String) : FormEntry
}

/** A file from a form, or one to send in a form. */
public class File internal constructor(internal val raw: dynamic) : FormEntry {
    public constructor(bytes: ByteArray, name: String, type: String = "application/octet-stream") :
        this(JsFile(arrayOf(bytes.toUint8Array()), name, jsObject("type" to type)))

    public val name: String get() = raw.name.unsafeCast<String>()
    public val size: Long get() = raw.size.unsafeCast<Double>().toLong()
    public val type: String get() = raw.type.unsafeCast<String>()
    public val lastModified: Instant
        get() = Instant.fromEpochMilliseconds(raw.lastModified.unsafeCast<Double>().toLong())

    public suspend fun bytes(): ByteArray = jsToByteArray(awaitJs<dynamic>(raw.arrayBuffer()))
    public suspend fun text(): String = awaitJs(raw.text())
    public fun stream(): ReadableStream = raw.stream().unsafeCast<ReadableStream>()
}

/** A form, as sent with `multipart/form-data` or `application/x-www-form-urlencoded`. */
public class FormData internal constructor(internal val raw: JsFormData) {
    public constructor() : this(JsFormData())

    /** The first entry called [name], or null. */
    public operator fun get(name: String): FormEntry? = raw.asDynamic().get(name).unsafeCast<Any?>()?.let(::entry)

    /** The first entry called [name] if it is a text field, or null. */
    public fun field(name: String): String? = (get(name) as? FormEntry.Field)?.value

    /** The first entry called [name] if it is a file, or null. */
    public fun file(name: String): File? = get(name) as? File

    public fun getAll(name: String): List<FormEntry> =
        raw.asDynamic().getAll(name).unsafeCast<Array<Any>>().map(::entry)

    public fun has(name: String): Boolean = raw.asDynamic().has(name).unsafeCast<Boolean>()

    public fun append(name: String, value: String) { raw.asDynamic().append(name, value) }
    public fun append(name: String, file: File) { raw.asDynamic().append(name, file.raw) }
    public operator fun set(name: String, value: String) { raw.asDynamic().set(name, value) }
    public operator fun set(name: String, file: File) { raw.asDynamic().set(name, file.raw) }
    public fun delete(name: String) { raw.asDynamic().delete(name) }

    private fun entry(value: Any): FormEntry = if (value is String) FormEntry.Field(value) else File(value)
}

@JsName("FormData")
internal external class JsFormData

@JsName("File")
private external class JsFile(parts: Array<Any>, name: String, options: dynamic)
