package dev.gwunderlabs.workerkt

import kotlin.time.Instant
import kotlinx.serialization.serializer

/** An [R2](https://developers.cloudflare.com/r2/) bucket. */
public class R2Bucket internal constructor(private val raw: dynamic) {
    /** The object's metadata without its body, or null if there is no such object. */
    public suspend fun head(key: String): R2Object? = objectOrNull(awaitJs<dynamic>(raw.head(key)))

    /**
     * The object, or null if there is none. If [onlyIf] does not hold, [R2Object.body] is null. [range]
     * reads only a part of the object.
     */
    public suspend fun get(key: String, onlyIf: R2Conditional? = null, range: R2Range? = null): R2Object? =
        objectOrNull(awaitJs<dynamic>(raw.get(key, jsObject("onlyIf" to onlyIf?.toJs(), "range" to range?.toJs()))))

    /**
     * Stores [value], or returns null if [onlyIf] does not hold. A streamed value needs a known length:
     * the body of a request that has one, or a flow converted with [asReadableStream] and a length. R2
     * rejects the upload if it does not match [checksum].
     */
    public suspend fun put(
        key: String,
        value: Body,
        httpMetadata: R2HttpMetadata? = null,
        customMetadata: Map<String, String>? = null,
        checksum: R2Checksum? = null,
        onlyIf: R2Conditional? = null,
        storageClass: String? = null,
    ): R2Object? {
        val options = jsObject(
            "httpMetadata" to httpMetadata?.toJs(),
            "customMetadata" to customMetadata?.toJsObject(),
            "onlyIf" to onlyIf?.toJs(),
            "storageClass" to storageClass,
        )
        if (checksum != null) options[checksum.algorithm] = checksum.bytes.toUint8Array()
        return objectOrNull(awaitJs<dynamic>(raw.put(key, value.raw, options)))
    }

    public suspend fun put(key: String, value: String): R2Object = put(key, Body.text(value))!!

    public suspend fun delete(key: String) { awaitJs<Unit>(raw.delete(key)) }

    /** Deletes up to 1000 [keys]. */
    public suspend fun delete(keys: List<String>) { awaitJs<Unit>(raw.delete(keys.toTypedArray())) }

    /**
     * Up to [limit] (at most 1000) objects in the order of their keys. If there are more, continue with
     * [R2List.cursor]. Keys with [delimiter] after the [prefix] are grouped into
     * [R2List.delimitedPrefixes]. Objects only have the metadata named in [include].
     */
    public suspend fun list(
        prefix: String? = null,
        limit: Int? = null,
        cursor: String? = null,
        delimiter: String? = null,
        startAfter: String? = null,
        include: Set<R2Include> = emptySet(),
    ): R2List {
        val options = jsObject(
            "prefix" to prefix, "limit" to limit, "cursor" to cursor, "delimiter" to delimiter,
            "startAfter" to startAfter, "include" to include.map { it.value }.toTypedArray(),
        )
        val result = awaitJs<dynamic>(raw.list(options))
        return R2List(
            objects = result.objects.unsafeCast<Array<dynamic>>().map { R2Object(it) },
            cursor = if (result.truncated.unsafeCast<Boolean>()) result.cursor.unsafeCast<String>() else null,
            delimitedPrefixes = result.delimitedPrefixes.unsafeCast<Array<String>>().toList(),
        )
    }

    /** Starts an upload in parts. All but the last have to be of the same size, at least 5 MiB. */
    public suspend fun createMultipartUpload(
        key: String,
        httpMetadata: R2HttpMetadata? = null,
        customMetadata: Map<String, String>? = null,
        storageClass: String? = null,
    ): R2MultipartUpload {
        val options = jsObject(
            "httpMetadata" to httpMetadata?.toJs(),
            "customMetadata" to customMetadata?.toJsObject(),
            "storageClass" to storageClass,
        )
        return R2MultipartUpload(awaitJs<dynamic>(raw.createMultipartUpload(key, options)))
    }

    /** Continues an upload, for example in a later request. Does not check that it exists. */
    public fun resumeMultipartUpload(key: String, uploadId: String): R2MultipartUpload =
        R2MultipartUpload(raw.resumeMultipartUpload(key, uploadId))

    private fun objectOrNull(value: dynamic): R2Object? = if (value == null) null else R2Object(value)
}

public class R2Object internal constructor(private val raw: dynamic) {
    public val key: String get() = raw.key.unsafeCast<String>()
    public val version: String get() = raw.version.unsafeCast<String>()
    public val size: Long get() = raw.size.unsafeCast<Double>().toLong()
    public val etag: String get() = raw.etag.unsafeCast<String>()

    /** The [etag] in quotes, as the `etag` header needs it. */
    public val httpEtag: String get() = raw.httpEtag.unsafeCast<String>()
    public val uploaded: Instant get() = jsDateToInstant(raw.uploaded)
    public val storageClass: String? get() = raw.storageClass.unsafeCast<String?>()
    public val customMetadata: Map<String, String> get() = jsObjectToStringMap(raw.customMetadata)
    public val httpMetadata: R2HttpMetadata get() = R2HttpMetadata.fromJs(raw.httpMetadata)

    /** The part of the object that [body] holds, or null if it was not read. */
    public val range: R2Range? get() = if (raw.range == null) null else R2Range.fromJs(raw.range)

    public val md5: ByteArray? get() = checksum("md5")
    public val sha1: ByteArray? get() = checksum("sha1")
    public val sha256: ByteArray? get() = checksum("sha256")
    public val sha384: ByteArray? get() = checksum("sha384")
    public val sha512: ByteArray? get() = checksum("sha512")

    /** The content, or null if only metadata was requested or the condition did not hold. */
    public val body: ReadableStream? get() = raw.body.unsafeCast<ReadableStream?>()

    public suspend fun text(): String = awaitJs(withBody().text())
    public suspend fun bytes(): ByteArray = jsToByteArray(awaitJs<dynamic>(withBody().arrayBuffer()))
    public suspend inline fun <reified T> json(): T = WorkerJson.decodeFromString(serializer<T>(), text())

    /** Sets the headers that match [httpMetadata], such as `content-type`. */
    public fun writeHttpMetadata(headers: Headers) { raw.writeHttpMetadata(headers) }

    private fun withBody(): dynamic {
        check(body != null) { "The object '$key' was returned without its body." }
        return raw
    }

    private fun checksum(algorithm: String): ByteArray? {
        val checksum = raw.checksums[algorithm]
        return if (checksum == null) null else jsToByteArray(checksum)
    }
}

/** Some of the objects of a bucket. [cursor] is null if there are no more. */
public class R2List(
    public val objects: List<R2Object>,
    public val cursor: String?,
    public val delimitedPrefixes: List<String>,
)

public enum class R2Include(internal val value: String) {
    HTTP_METADATA("httpMetadata"), CUSTOM_METADATA("customMetadata")
}

public data class R2HttpMetadata(
    val contentType: String? = null,
    val contentLanguage: String? = null,
    val contentDisposition: String? = null,
    val contentEncoding: String? = null,
    val cacheControl: String? = null,
    val cacheExpiry: Instant? = null,
) {
    internal fun toJs(): dynamic = jsObject(
        "contentType" to contentType,
        "contentLanguage" to contentLanguage,
        "contentDisposition" to contentDisposition,
        "contentEncoding" to contentEncoding,
        "cacheControl" to cacheControl,
        "cacheExpiry" to cacheExpiry?.toJsDate(),
    )

    internal companion object {
        fun fromJs(raw: dynamic): R2HttpMetadata = if (raw == null) R2HttpMetadata() else R2HttpMetadata(
            contentType = raw.contentType.unsafeCast<String?>(),
            contentLanguage = raw.contentLanguage.unsafeCast<String?>(),
            contentDisposition = raw.contentDisposition.unsafeCast<String?>(),
            contentEncoding = raw.contentEncoding.unsafeCast<String?>(),
            cacheControl = raw.cacheControl.unsafeCast<String?>(),
            cacheExpiry = if (raw.cacheExpiry == null) null else jsDateToInstant(raw.cacheExpiry),
        )
    }
}

/** A condition on the object that is already stored. */
public data class R2Conditional(
    val etagMatches: String? = null,
    val etagDoesNotMatch: String? = null,
    val uploadedBefore: Instant? = null,
    val uploadedAfter: Instant? = null,
) {
    internal fun toJs(): dynamic = jsObject(
        "etagMatches" to etagMatches,
        "etagDoesNotMatch" to etagDoesNotMatch,
        "uploadedBefore" to uploadedBefore?.toJsDate(),
        "uploadedAfter" to uploadedAfter?.toJsDate(),
    )
}

/** A part of an object. */
public sealed interface R2Range {
    /** [length] bytes from [offset], or all the rest if it is null. */
    public data class Slice(val offset: Long = 0, val length: Long? = null) : R2Range

    /** The last [length] bytes. */
    public data class Suffix(val length: Long) : R2Range

    public companion object {
        internal fun fromJs(raw: dynamic): R2Range {
            fun long(value: dynamic): Long? = value.unsafeCast<Double?>()?.toLong()
            return long(raw.suffix)?.let(::Suffix) ?: Slice(long(raw.offset) ?: 0, long(raw.length))
        }
    }
}

private fun R2Range.toJs(): dynamic = when (this) {
    is R2Range.Slice -> jsObject("offset" to offset.toDouble(), "length" to length?.toDouble())
    is R2Range.Suffix -> jsObject("suffix" to length.toDouble())
}

public class R2Checksum private constructor(internal val algorithm: String, internal val bytes: ByteArray) {
    public companion object {
        public fun md5(bytes: ByteArray): R2Checksum = R2Checksum("md5", bytes)
        public fun sha1(bytes: ByteArray): R2Checksum = R2Checksum("sha1", bytes)
        public fun sha256(bytes: ByteArray): R2Checksum = R2Checksum("sha256", bytes)
        public fun sha384(bytes: ByteArray): R2Checksum = R2Checksum("sha384", bytes)
        public fun sha512(bytes: ByteArray): R2Checksum = R2Checksum("sha512", bytes)
    }
}

public class R2MultipartUpload internal constructor(private val raw: dynamic) {
    public val key: String get() = raw.key.unsafeCast<String>()
    public val uploadId: String get() = raw.uploadId.unsafeCast<String>()

    /** Uploads one part. Part numbers start at 1. Keep the result for [complete]. */
    public suspend fun uploadPart(partNumber: Int, value: Body): R2UploadedPart {
        val part = awaitJs<dynamic>(raw.uploadPart(partNumber, value.raw))
        return R2UploadedPart(part.partNumber.unsafeCast<Int>(), part.etag.unsafeCast<String>())
    }

    public suspend fun complete(parts: List<R2UploadedPart>): R2Object {
        val uploaded = parts.map { jsObject("partNumber" to it.partNumber, "etag" to it.etag) }.toTypedArray()
        return R2Object(awaitJs<dynamic>(raw.complete(uploaded)))
    }

    public suspend fun abort() { awaitJs<Unit>(raw.abort()) }
}

public data class R2UploadedPart(val partNumber: Int, val etag: String)
