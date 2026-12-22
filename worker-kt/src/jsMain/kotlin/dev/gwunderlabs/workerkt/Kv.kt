package dev.gwunderlabs.workerkt

import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.serializer

/**
 * A [Workers KV](https://developers.cloudflare.com/kv/) namespace.
 *
 * Where a method takes a `cacheTtl`, that is how long the data center may keep the value it read. Longer
 * means faster reads and later updates.
 */
public class KvNamespace internal constructor(private val raw: dynamic) {
    /** The value of [key] as text, or null. */
    public suspend fun get(key: String, cacheTtl: Duration? = null): String? = read(key, "text", cacheTtl)

    /** The value of [key] decoded from JSON, or null. */
    public suspend inline fun <reified T : Any> getJson(key: String, cacheTtl: Duration? = null): T? =
        get(key, cacheTtl)?.let { WorkerJson.decodeFromString(serializer<T>(), it) }

    public suspend fun getBytes(key: String, cacheTtl: Duration? = null): ByteArray? {
        val value = read<dynamic>(key, "arrayBuffer", cacheTtl)
        return if (value == null) null else jsToByteArray(value)
    }

    public suspend fun getStream(key: String, cacheTtl: Duration? = null): ReadableStream? =
        read(key, "stream", cacheTtl)

    /** Like [get], together with the metadata stored with the value. */
    public suspend fun getWithMetadata(key: String, cacheTtl: Duration? = null): KvEntry<String> =
        readWithMetadata(key, "text", cacheTtl) { it.unsafeCast<String>() }

    public suspend inline fun <reified T : Any> getJsonWithMetadata(key: String, cacheTtl: Duration? = null): KvEntry<T> =
        getWithMetadata(key, cacheTtl).decodeJson(serializer<T>())

    public suspend fun getBytesWithMetadata(key: String, cacheTtl: Duration? = null): KvEntry<ByteArray> =
        readWithMetadata(key, "arrayBuffer", cacheTtl) { jsToByteArray(it) }

    public suspend fun getStreamWithMetadata(key: String, cacheTtl: Duration? = null): KvEntry<ReadableStream> =
        readWithMetadata(key, "stream", cacheTtl) { it.unsafeCast<ReadableStream>() }

    /** The values of up to 100 [keys]. Those that do not exist map to null. */
    public suspend fun getAll(keys: List<String>, cacheTtl: Duration? = null): Map<String, String?> {
        if (keys.isEmpty()) return emptyMap()
        return jsMapToMap(read(keys.toTypedArray(), "text", cacheTtl)) { it.unsafeCast<String?>() }
    }

    public suspend inline fun <reified T : Any> getAllJson(keys: List<String>, cacheTtl: Duration? = null): Map<String, T?> =
        getAll(keys, cacheTtl).mapValues { (_, value) -> value?.let { WorkerJson.decodeFromString(serializer<T>(), it) } }

    public suspend fun getAllWithMetadata(keys: List<String>, cacheTtl: Duration? = null): Map<String, KvEntry<String>> {
        if (keys.isEmpty()) return emptyMap()
        val entries = awaitJs<dynamic>(raw.getWithMetadata(keys.toTypedArray(), readOptions("text", cacheTtl)))
        return jsMapToMap(entries) { entry ->
            if (entry == null) KvEntry(null, null) else KvEntry(entry.value.unsafeCast<String?>(), jsToJsonElement(entry.metadata))
        }
    }

    public suspend inline fun <reified T : Any> getAllJsonWithMetadata(
        keys: List<String>, cacheTtl: Duration? = null,
    ): Map<String, KvEntry<T>> = getAllWithMetadata(keys, cacheTtl).mapValues { it.value.decodeJson(serializer<T>()) }

    /**
     * Stores [value], which other data centers may take a minute or more to see. It is deleted
     * at [expiration] or after [expirationTtl], which must be at least a minute away. [metadata] is up to
     * 1 KiB of JSON that is returned with the value and by [list]; create it with [jsonOf].
     */
    public suspend fun put(
        key: String,
        value: Body,
        expiration: Instant? = null,
        expirationTtl: Duration? = null,
        metadata: JsonElement? = null,
    ) {
        val options = jsObject(
            "expiration" to expiration?.epochSeconds?.toDouble(),
            "expirationTtl" to expirationTtl?.inWholeSeconds?.toDouble(),
            "metadata" to metadata?.toJs(),
        )
        awaitJs<Unit>(raw.put(key, value.raw ?: "", options))
    }

    /** Stores text. See the other [put]. */
    public suspend fun put(
        key: String,
        value: String,
        expiration: Instant? = null,
        expirationTtl: Duration? = null,
        metadata: JsonElement? = null,
    ): Unit = put(key, Body.text(value), expiration, expirationTtl, metadata)

    public suspend fun delete(key: String) { awaitJs<Unit>(raw.delete(key)) }

    /** Up to [limit] (at most 1000) keys. If there are more, continue with [KvList.cursor]. */
    public suspend fun list(prefix: String? = null, limit: Int? = null, cursor: String? = null): KvList {
        val result = awaitJs<dynamic>(raw.list(jsObject("prefix" to prefix, "limit" to limit, "cursor" to cursor)))
        val keys = result.keys.unsafeCast<Array<dynamic>>().map { key ->
            KvKey(
                name = key.name.unsafeCast<String>(),
                expiration = key.expiration.unsafeCast<Double?>()?.let { Instant.fromEpochSeconds(it.toLong()) },
                metadata = jsToJsonElement(key.metadata),
            )
        }
        return KvList(keys, if (result.list_complete.unsafeCast<Boolean>()) null else result.cursor.unsafeCast<String>())
    }

    private suspend fun <T> read(key: Any, type: String, cacheTtl: Duration?): T =
        awaitJs(raw.get(key, readOptions(type, cacheTtl)))

    private suspend fun <T : Any> readWithMetadata(
        key: String, type: String, cacheTtl: Duration?, decode: (dynamic) -> T,
    ): KvEntry<T> {
        val result = awaitJs<dynamic>(raw.getWithMetadata(key, readOptions(type, cacheTtl)))
        return KvEntry(if (result.value == null) null else decode(result.value), jsToJsonElement(result.metadata))
    }

    private fun readOptions(type: String, cacheTtl: Duration?): dynamic =
        jsObject("type" to type, "cacheTtl" to cacheTtl?.inWholeSeconds?.toDouble())
}

/** A value and its metadata, each null if missing. */
public data class KvEntry<T : Any>(val value: T?, val metadata: JsonElement?) {
    public inline fun <reified M : Any> metadata(): M? = metadata?.let { WorkerJson.decodeFromJsonElement<M>(it) }
}

@PublishedApi
internal fun <T : Any> KvEntry<String>.decodeJson(serializer: KSerializer<T>): KvEntry<T> =
    KvEntry(value?.let { WorkerJson.decodeFromString(serializer, it) }, metadata)

public data class KvKey(val name: String, val expiration: Instant?, val metadata: JsonElement?) {
    public inline fun <reified M : Any> metadata(): M? = metadata?.let { WorkerJson.decodeFromJsonElement<M>(it) }
}

/** Some of the keys of a namespace. [cursor] is null if there are no more. */
public data class KvList(val keys: List<KvKey>, val cursor: String?)
