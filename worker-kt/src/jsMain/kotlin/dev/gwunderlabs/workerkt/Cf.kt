
package dev.gwunderlabs.workerkt

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.serializer

/** What Cloudflare knows about an incoming request. Most of it is missing during local development. */
public class Cf internal constructor(public val raw: Any) {
    private val cf: dynamic = raw

    /** The airport code of the data center that received the request. */
    public val colo: String? get() = string("colo")
    public val asn: Int? get() = cf.asn.unsafeCast<Int?>()
    public val asOrganization: String? get() = string("asOrganization")
    public val httpProtocol: String? get() = string("httpProtocol")
    public val requestPriority: RequestPriority? get() = string("requestPriority")?.let(RequestPriority::parse)
    public val tlsCipher: String? get() = string("tlsCipher")
    public val tlsVersion: String? get() = string("tlsVersion")
    public val tlsClientAuth: TlsClientAuth? get() = decode("tlsClientAuth")
    public val botManagement: BotManagement? get() = decode("botManagement")
    public val verifiedBotCategory: String? get() = string("verifiedBotCategory")

    public val country: String? get() = string("country")
    public val isEuCountry: Boolean get() = string("isEUCountry") == "1"
    public val continent: String? get() = string("continent")
    public val city: String? get() = string("city")
    public val postalCode: String? get() = string("postalCode")
    public val metroCode: String? get() = string("metroCode")
    public val region: String? get() = string("region")
    public val regionCode: String? get() = string("regionCode")
    public val latitude: Double? get() = string("latitude")?.toDoubleOrNull()
    public val longitude: Double? get() = string("longitude")?.toDoubleOrNull()

    /** The time zone's IANA name, such as `Europe/Berlin`. */
    public val timezone: String? get() = string("timezone")

    /** The metadata of the custom hostname, for Cloudflare for SaaS. */
    public inline fun <reified T : Any> hostMetadata(): T? {
        val metadata = raw.asDynamic().hostMetadata
        return if (metadata == null) null else decodeJs(serializer<T>(), metadata)
    }

    private fun string(name: String): String? = cf[name].unsafeCast<Any?>()?.toString()

    private inline fun <reified T : Any> decode(name: String): T? {
        val value = cf[name]
        return if (value == null) null else decodeJs(serializer<T>(), value)
    }
}

/** The priority a browser asked for over HTTP/2 or HTTP/3. */
public data class RequestPriority(
    val weight: Int, val exclusive: Boolean, val group: Int, val groupWeight: Int,
) {
    internal companion object {
        /** Parses, for example, `weight=192;exclusive=0;group=3;group-weight=127`. */
        fun parse(text: String): RequestPriority? {
            val values = text.split(";").associate { it.substringBefore("=") to it.substringAfter("=").toIntOrNull() }
            return RequestPriority(
                weight = values["weight"] ?: return null,
                exclusive = values["exclusive"] == 1,
                group = values["group"] ?: 0,
                groupWeight = values["group-weight"] ?: 0,
            )
        }
    }
}

@Serializable
public data class BotManagement(
    val score: Int = 0,
    val verifiedBot: Boolean = false,
    val staticResource: Boolean = false,
    val corporateProxy: Boolean = false,
    val ja3Hash: String? = null,
    val ja4: String? = null,
    val jsDetection: JsDetection? = null,
    val detectionIds: List<Int> = emptyList(),
)

@Serializable
public data class JsDetection(val passed: Boolean = false)

/** The client's certificate, for mTLS. */
@Serializable
public data class TlsClientAuth(
    val certPresented: String = "0",
    val certVerified: String = "NONE",
    @SerialName("certIssuerDN") val certIssuerDn: String = "",
    @SerialName("certSubjectDN") val certSubjectDn: String = "",
    @SerialName("certIssuerDNRFC2253") val certIssuerDnRfc2253: String = "",
    @SerialName("certSubjectDNRFC2253") val certSubjectDnRfc2253: String = "",
    @SerialName("certIssuerDNLegacy") val certIssuerDnLegacy: String = "",
    @SerialName("certSubjectDNLegacy") val certSubjectDnLegacy: String = "",
    val certSerial: String = "",
    @SerialName("certFingerprintSHA1") val certFingerprintSha1: String = "",
    @SerialName("certFingerprintSHA256") val certFingerprintSha256: String = "",
    val certNotBefore: String = "",
    val certNotAfter: String = "",
)

/** How Cloudflare should treat a request the Worker sends. Whatever is null keeps the zone's setting. */
@Serializable
public data class CfProperties(
    val cacheEverything: Boolean? = null,
    val cacheKey: String? = null,
    val cacheTags: List<String>? = null,
    /** Seconds. */
    val cacheTtl: Int? = null,
    /** Seconds by status code or range, such as `"200-299" to 60`. */
    val cacheTtlByStatus: Map<String, Int>? = null,
    val apps: Boolean? = null,
    val image: ImageOptions? = null,
    val minify: Minify? = null,
    val mirage: Boolean? = null,
    val polish: Polish? = null,
    val resolveOverride: String? = null,
    val scrapeShield: Boolean? = null,
)

@Serializable
public data class Minify(
    @SerialName("javascript") val js: Boolean = false,
    val html: Boolean = false,
    val css: Boolean = false,
)

@Serializable
public enum class Polish {
    @SerialName("off") OFF,
    @SerialName("lossy") LOSSY,
    @SerialName("lossless") LOSSLESS,
}

/** [Image transformations](https://developers.cloudflare.com/images/transform-images/transform-via-workers/). */
@Serializable
public data class ImageOptions(
    val anim: Boolean? = null,
    val background: String? = null,
    val blur: Int? = null,
    val border: Border? = null,
    val brightness: Double? = null,
    /** `fast` to favor speed over size. */
    val compression: String? = null,
    val contrast: Double? = null,
    val dpr: Double? = null,
    val draw: List<Overlay>? = null,
    val fit: Fit? = null,
    val flip: Flip? = null,
    val format: Format? = null,
    val gamma: Double? = null,
    val gravity: Gravity? = null,
    val height: Int? = null,
    val metadata: Metadata? = null,
    /** `redirect` to answer with the original image if the transformation fails. */
    val onerror: String? = null,
    /** `share-publicly` to forward credentials to the origin and still cache the result. */
    @SerialName("origin-auth") val originAuth: String? = null,
    val quality: Quality? = null,
    val rotate: Int? = null,
    val saturation: Double? = null,
    val sharpen: Double? = null,
    val trim: Trim? = null,
    val width: Int? = null,
) {
    @Serializable
    public data class Border(
        val color: String,
        /** The width of all sides, or null to give them separately. */
        val width: Int? = null,
        val top: Int? = null, val right: Int? = null, val bottom: Int? = null, val left: Int? = null,
    )

    @Serializable
    public data class Overlay(
        val url: String,
        val opacity: Double? = null,
        /** `true`, `"x"` or `"y"`, wrapped with [jsonOf]. */
        val repeat: JsonElement? = null,
        val top: Int? = null, val right: Int? = null, val bottom: Int? = null, val left: Int? = null,
        val width: Int? = null, val height: Int? = null,
    )

    @Serializable
    public enum class Fit {
        @SerialName("scale-down") SCALE_DOWN,
        @SerialName("contain") CONTAIN,
        @SerialName("cover") COVER,
        @SerialName("crop") CROP,
        @SerialName("pad") PAD,
    }

    @Serializable
    public enum class Flip {
        @SerialName("h") HORIZONTAL,
        @SerialName("v") VERTICAL,
        @SerialName("hv") BOTH,
    }

    @Serializable
    public enum class Format {
        @SerialName("avif") AVIF,
        @SerialName("webp") WEBP,
        @SerialName("json") JSON,
        @SerialName("jpeg") JPEG,
        @SerialName("png") PNG,
        @SerialName("baseline-jpeg") BASELINE_JPEG,
        @SerialName("png-force") PNG_FORCE,
        @SerialName("svg") SVG,
    }

    @Serializable
    public enum class Metadata {
        @SerialName("keep") KEEP,
        @SerialName("copyright") COPYRIGHT,
        @SerialName("none") NONE,
    }

    /** The part of the image to keep when cropping. */
    @Serializable
    public value class Gravity private constructor(private val value: JsonElement) {
        public companion object {
            /** `auto`, `left`, `right`, `top` or `bottom`. */
            public fun side(side: String): Gravity = Gravity(jsonOf(side))

            /** Coordinates from 0.0 (top or left) to 1.0. */
            public fun at(x: Double, y: Double): Gravity = Gravity(jsonOf(mapOf("x" to x, "y" to y)))
        }
    }

    @Serializable
    public value class Quality private constructor(private val value: JsonElement) {
        public companion object {
            /** From 1 to 100. */
            public fun of(quality: Int): Quality = Quality(jsonOf(quality))

            /** `low`, `medium-low`, `medium-high` or `high`. */
            public fun named(quality: String): Quality = Quality(jsonOf(quality))
        }
    }

    @Serializable
    public data class Trim(
        val top: Int? = null, val right: Int? = null, val bottom: Int? = null, val left: Int? = null,
        val width: Int? = null, val height: Int? = null,
    )
}

private val JsonWithoutNulls = Json { explicitNulls = false }

/** Encodes [value] for APIs that tell a missing property from a null one. */
internal fun <T> encodeJsWithoutNulls(serializer: SerializationStrategy<T>, value: T): dynamic =
    JSON.parse(JsonWithoutNulls.encodeToString(serializer, value))
