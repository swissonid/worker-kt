@file:OptIn(ExperimentalSerializationApi::class)

package dev.gwunderlabs.workerkt

import kotlin.js.Date
import kotlin.js.Promise
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.await
import kotlinx.coroutines.promise
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromDynamic
import kotlinx.serialization.json.encodeToDynamic
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.serializer

/** The JSON configuration used wherever this library converts between Kotlin and JavaScript values. */
public val WorkerJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** Converts [value] to JSON, for the parameters that accept arbitrary data, such as KV metadata. */
public inline fun <reified T> jsonOf(value: T): JsonElement = WorkerJson.encodeToJsonElement(value)

/**
 * Runs [block] with the dispatcher a Worker needs, which handlers already use.
 *
 * Only exported `suspend` functions, that is RPC methods, start without a dispatcher. Wrap their body
 * in this before starting coroutines with `launch` or `async`, which would otherwise pick
 * [Dispatchers.Default]. That one drains a single queue for the whole isolate, so a coroutine could
 * resume inside another request, where the runtime forbids using the first request's I/O objects.
 * [Dispatchers.Unconfined] resumes directly in the promise callback, which belongs to the right one.
 */
public suspend fun <T> workerScope(block: suspend CoroutineScope.() -> T): T =
    withContext(Dispatchers.Unconfined, block)

internal fun <T> workerPromise(block: suspend CoroutineScope.() -> T): Promise<T> =
    CoroutineScope(Dispatchers.Unconfined).promise(block = block)

/** Like [workerPromise], but resolves to `undefined`, as the runtime expects of event handlers. */
internal fun eventPromise(block: suspend CoroutineScope.() -> Unit): Promise<dynamic> =
    workerPromise { block(); undefined }

internal suspend fun <T> awaitJs(promise: dynamic): T = promise.unsafeCast<Promise<T>>().await()

/** A plain JavaScript object with the [entries] that are not null. */
internal fun jsObject(vararg entries: Pair<String, Any?>): dynamic {
    val result = js("({})")
    for ((key, value) in entries) if (value != null) result[key] = value
    return result
}

internal fun Map<String, Any?>.toJsObject(): dynamic = jsObject(*map { it.toPair() }.toTypedArray())

internal fun jsObjectToStringMap(value: dynamic): Map<String, String> {
    if (value == null) return emptyMap()
    return js("Object").keys(value).unsafeCast<Array<String>>().associateWith { value[it].unsafeCast<String>() }
}

/** Decodes a JavaScript `Map` with string keys. */
internal fun <T> jsMapToMap(map: dynamic, decode: (dynamic) -> T): Map<String, T> {
    val result = LinkedHashMap<String, T>()
    map.forEach { value: dynamic, key: String -> result[key] = decode(value) }
    return result
}

@PublishedApi
internal fun <T> encodeJs(serializer: SerializationStrategy<T>, value: T): dynamic =
    WorkerJson.encodeToDynamic(serializer, value)

@PublishedApi
internal fun <T> decodeJs(serializer: DeserializationStrategy<T>, value: dynamic): T =
    try {
        WorkerJson.decodeFromDynamic(serializer, if (value === undefined) null else value)
    } catch (e: Throwable) {
        throw describeMismatch(serializer, value, e)
    }

/** Decoding JavaScript values fails without saying where, so this decodes the same data as JSON. */
private fun describeMismatch(serializer: DeserializationStrategy<*>, value: dynamic, cause: Throwable): Throwable {
    val details = try {
        WorkerJson.decodeFromString(serializer, JSON.stringify(value.unsafeCast<Any>()))
        cause.message
    } catch (e: Throwable) {
        e.message?.lineSequence()?.first()
    }
    return SerializationException("Cannot decode ${serializer.descriptor.serialName}, invalid type: $details", cause)
}

/** Durable Object storage keeps binary data as it is, which is smaller than an array of numbers. */
@PublishedApi
internal fun <T> encodeStored(serializer: SerializationStrategy<T>, value: T): dynamic =
    if (value is ByteArray) value.toUint8Array() else encodeJs(serializer, value)

internal fun <T> decodeStored(serializer: DeserializationStrategy<T>, value: dynamic): T {
    val isBinary = isJsInstance(value, "Uint8Array") || isJsInstance(value, "ArrayBuffer")
    // Copied, because the runtime may hand out the value in its in-memory cache.
    if (isBinary) return decodeJs(serializer, js("Array").from(jsToByteArray(value)))
    return decodeJs(serializer, value)
}

internal fun JsonElement.toJs(): dynamic = JSON.parse(toString())

internal fun jsToJsonElement(value: dynamic): JsonElement? =
    if (value == null) null else WorkerJson.parseToJsonElement(JSON.stringify(value.unsafeCast<Any>()))

internal fun Instant.toJsDate(): Date = Date(toEpochMilliseconds().toDouble())

internal fun jsDateToInstant(date: dynamic): Instant =
    Instant.fromEpochMilliseconds(date.getTime().unsafeCast<Double>().toLong())

// Kotlin's ByteArray is an Int8Array, while the runtime's APIs use Uint8Array and ArrayBuffer. These
// share the underlying memory, so converting does not copy.

internal external class Uint8Array(buffer: dynamic, byteOffset: Int, length: Int)

private external class Int8Array(buffer: dynamic, byteOffset: Int, length: Int)

internal fun ByteArray.toUint8Array(): Uint8Array {
    val self = asDynamic()
    return Uint8Array(self.buffer, self.byteOffset.unsafeCast<Int>(), size)
}

/** Converts an `ArrayBuffer` or any view of one. */
internal fun jsToByteArray(data: dynamic): ByteArray {
    val isView = data.buffer != undefined
    val buffer = if (isView) data.buffer else data
    val offset = if (isView) data.byteOffset.unsafeCast<Int>() else 0
    return Int8Array(buffer, offset, data.byteLength.unsafeCast<Int>()).unsafeCast<ByteArray>()
}

internal fun isJsInstance(value: dynamic, type: String): Boolean =
    js("Object").prototype.toString.call(value).unsafeCast<String>() == "[object $type]"

private const val MAX_SAFE_INTEGER = 9007199254740991L

/** Converts a Kotlin value to what D1 and Durable Object SQL accept as a bound parameter. */
internal fun toSqlValue(value: Any?): Any? = when (value) {
    null, is String -> value
    // Durable Object SQL rejects booleans, and SQLite stores them as integers anyway.
    is Boolean -> if (value) 1 else 0
    is Long -> {
        require(value in -MAX_SAFE_INTEGER..MAX_SAFE_INTEGER) {
            "$value cannot be stored exactly: integers are limited to 53 bits."
        }
        value.toDouble()
    }
    is Number -> value
    is ByteArray -> value.toUint8Array()
    else -> throw IllegalArgumentException("Cannot bind a value of type ${value::class.simpleName}.")
}

/** Decodes a row, mapping SQLite's integers to [Boolean] and its blobs to [ByteArray] properties. */
@PublishedApi
internal fun <T> decodeRow(deserializer: DeserializationStrategy<T>, row: dynamic): T {
    val copy = js("({})")
    for (column in js("Object").keys(row).unsafeCast<Array<String>>()) {
        copy[column] = fromSqlValue(row[column], deserializer.descriptor.elementOrNull(column))
    }
    return decodeJs(deserializer, copy)
}

private fun SerialDescriptor.elementOrNull(name: String): SerialDescriptor? =
    getElementIndex(name).takeIf { it != CompositeDecoder.UNKNOWN_NAME }?.let(::getElementDescriptor)

private fun fromSqlValue(value: dynamic, type: SerialDescriptor?): dynamic = when {
    type?.kind == PrimitiveKind.BOOLEAN && jsTypeOf(value.unsafeCast<Any?>()) == "number" -> value != 0
    // D1 returns blobs as arrays of unsigned bytes, Durable Objects as an ArrayBuffer.
    js("Array").isArray(value) -> value.map { byte: Int -> byte.toByte() }
    isJsInstance(value, "ArrayBuffer") -> js("Array").from(jsToByteArray(value))
    else -> value
}
