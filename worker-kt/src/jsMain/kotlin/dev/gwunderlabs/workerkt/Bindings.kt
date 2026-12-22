package dev.gwunderlabs.workerkt

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer

/** [Workers AI](https://developers.cloudflare.com/workers-ai/). */
public class Ai internal constructor(private val raw: dynamic) {
    /** Runs [model] and decodes its answer. */
    public suspend inline fun <reified I, reified O> run(model: String, input: I): O =
        run(model, encodeJs(serializer<I>(), input), serializer<O>())

    /** Runs a [model] that answers with binary data, or with text if the input asks for streaming. */
    public suspend inline fun <reified I> runStream(model: String, input: I): ReadableStream =
        runStream(model, encodeJs(serializer<I>(), input).unsafeCast<Any>())

    @PublishedApi
    internal suspend fun <O> run(model: String, input: dynamic, deserializer: DeserializationStrategy<O>): O =
        decodeJs(deserializer, awaitJs<dynamic>(raw.run(model, input)))

    @PublishedApi
    @JsName("runStreamRaw")
    internal suspend fun runStream(model: String, input: Any): ReadableStream {
        val output = awaitJs<dynamic>(raw.run(model, input))
        check(isJsInstance(output, "ReadableStream")) { "$model did not answer with a stream. Use run() instead." }
        return output.unsafeCast<ReadableStream>()
    }
}

/** Writes to [Workers Analytics Engine](https://developers.cloudflare.com/analytics/analytics-engine/). */
public class AnalyticsEngineDataset internal constructor(private val raw: dynamic) {
    /** Records a data point in the background. [blobs] are strings or byte arrays; [index] is for sampling. */
    public fun writeDataPoint(index: String? = null, blobs: List<Any> = emptyList(), doubles: List<Double> = emptyList()) {
        val values = blobs.map {
            when (it) {
                is String -> it
                // Only whole buffers are accepted, so a view of a larger one has to be copied.
                is ByteArray -> it.copyOf().asDynamic().buffer
                else -> throw IllegalArgumentException("A blob must be a String or a ByteArray.")
            }
        }
        val point = jsObject(
            "indexes" to index?.let { arrayOf(it) },
            "blobs" to values.toTypedArray(),
            "doubles" to doubles.toTypedArray(),
        )
        raw.writeDataPoint(point)
    }
}

/** The credentials of a database behind [Hyperdrive](https://developers.cloudflare.com/hyperdrive/). */
public class Hyperdrive internal constructor(private val raw: dynamic) {
    public val connectionString: String get() = raw.connectionString.unsafeCast<String>()
    public val host: String get() = raw.host.unsafeCast<String>()
    public val port: Int get() = raw.port.unsafeCast<Int>()
    public val user: String get() = raw.user.unsafeCast<String>()
    public val password: String get() = raw.password.unsafeCast<String>()
    public val database: String get() = raw.database.unsafeCast<String>()

    public fun connect(): Socket = Socket(raw.connect())
}

public class RateLimiter internal constructor(private val raw: dynamic) {
    /** Counts a request for [key] and returns whether it is still within the limit. */
    public suspend fun limit(key: String): Boolean =
        awaitJs<dynamic>(raw.limit(jsObject("key" to key))).success.unsafeCast<Boolean>()
}

/** A secret from the account-wide [Secrets Store](https://developers.cloudflare.com/secrets-store/). */
public class SecretsStoreSecret internal constructor(private val raw: dynamic) {
    /** The secret's value. Throws if it does not exist. */
    public suspend fun get(): String = awaitJs(raw.get())
}

/** The deployed version of the Worker. */
@Serializable
public data class VersionMetadata(val id: String, val tag: String, val timestamp: String = "")

/** The [container](https://developers.cloudflare.com/containers/) of a Durable Object. */
public class Container internal constructor(private val raw: dynamic) {
    public val running: Boolean get() = raw.running.unsafeCast<Boolean>()

    /** The images from the Worker's configuration by name. Empty unless `scheduling_policy` is `durable_object`. */
    public val images: Map<String, String> get() = jsObjectToStringMap(raw.images)

    /**
     * Starts the container without waiting for it to accept connections.
     *
     * With the scheduling policy `durable_object`, an [image] is needed, usually one of [images], and
     * [instance] is its size, such as `basic`. Otherwise both come from the configuration.
     */
    public fun start(
        entrypoint: List<String>? = null,
        env: Map<String, String> = emptyMap(),
        enableInternet: Boolean = false,
        image: String? = null,
        instance: String? = null,
    ) {
        raw.start(
            jsObject(
                "entrypoint" to entrypoint?.toTypedArray(),
                "env" to env.toJsObject(),
                "enableInternet" to enableInternet,
                "image" to image,
                "instance" to instance,
            ),
        )
    }

    /** Waits for the container to exit. Throws if it exits with an error. */
    public suspend fun waitForExit() { awaitJs<Unit>(raw.monitor()) }

    /** Stops the container. [waitForExit] throws [reason] if there is one. */
    public suspend fun destroy(reason: String? = null) { awaitJs<Unit>(raw.destroy(reason ?: undefined)) }

    /** Sends a signal, such as 15 for SIGTERM. */
    public fun signal(number: Int) { raw.signal(number) }

    /** Sends requests to the server listening on [port] inside the container. */
    public fun port(port: Int): Fetcher = Fetcher(raw.getTcpPort(port))
}
