package dev.gwunderlabs.workerkt

import dev.gwunderlabs.workerkt.runtime.JsDurableObject
import kotlin.js.Promise
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer

/**
 * An object with an identity and storage of its own. There is one instance of it worldwide.
 *
 * ```
 * @JsExport
 * class Counter(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
 *     override suspend fun fetch(request: Request): Response {
 *         val count = (ctx.storage.get<Int>("count") ?: 0) + 1
 *         ctx.storage.put("count", count)
 *         return Response.text("$count")
 *     }
 * }
 * ```
 *
 * [JsExport] makes the class visible to the runtime; its name is the `class_name` of the wrangler
 * configuration. Public methods can be called over RPC, as described at [WorkerEntrypoint].
 */
public abstract class DurableObject(
    protected val ctx: DurableObjectState,
    protected val env: Env,
) : JsDurableObject(ctx, env) {
    public open suspend fun fetch(request: Request): Response = notImplemented("fetch")

    /** Called at the time set with [DurableObjectStorage.setAlarm]. Retried if it throws. */
    public open suspend fun alarm(info: AlarmInfo): Unit = notImplemented("alarm")

    /** Called for sockets accepted with [acceptWebSocket], even if the object was evicted meanwhile. */
    public open suspend fun webSocketMessage(socket: WebSocket, message: WebSocketMessage): Unit =
        notImplemented("webSocketMessage")

    public open suspend fun webSocketClose(socket: WebSocket, event: WebSocketClose) {}

    public open suspend fun webSocketError(socket: WebSocket, error: Throwable) {
        console.error(error)
    }

    /** Serves a connection opened with [Fetcher.connect]. The socket closes when this returns. */
    public open suspend fun connect(socket: Socket): Unit = notImplemented("connect")

    // What the runtime calls.

    @JsName("fetch")
    internal fun jsFetch(request: JsRequest): Promise<JsResponse> = respond { fetch(Request(request)) }

    @JsName("alarm")
    internal fun jsAlarm(info: dynamic): Promise<dynamic> = eventPromise {
        alarm(AlarmInfo(info?.retryCount.unsafeCast<Int?>() ?: 0, info?.isRetry.unsafeCast<Boolean?>() ?: false))
    }

    @JsName("webSocketMessage")
    internal fun jsWebSocketMessage(socket: JsWebSocket, message: dynamic): Promise<dynamic> =
        eventPromise { webSocketMessage(WebSocket(socket), WebSocketMessage.fromJs(message)) }

    @JsName("webSocketClose")
    internal fun jsWebSocketClose(socket: JsWebSocket, code: Int, reason: String, wasClean: Boolean): Promise<dynamic> =
        eventPromise { webSocketClose(WebSocket(socket), WebSocketClose(code, reason, wasClean)) }

    @JsName("webSocketError")
    internal fun jsWebSocketError(socket: JsWebSocket, error: dynamic): Promise<dynamic> =
        eventPromise { webSocketError(WebSocket(socket), jsToThrowable(error)) }

    @JsName("connect")
    internal fun jsConnect(socket: dynamic): Promise<dynamic> = eventPromise { connect(Socket(socket)) }
}

public data class AlarmInfo(val retryCount: Int, val isRetry: Boolean)

/** A Durable Object binding, which creates and finds the objects of one class. */
public class DurableObjectNamespace internal constructor(private val raw: dynamic) {
    /** The object called [name]. It is created on first use, close to that caller or to [locationHint]. */
    public fun getByName(name: String, locationHint: String? = null): DurableObjectStub =
        DurableObjectStub(raw.getByName(name, jsObject("locationHint" to locationHint)))

    public fun get(id: DurableObjectId, locationHint: String? = null): DurableObjectStub =
        DurableObjectStub(raw.get(id.raw, jsObject("locationHint" to locationHint)))

    public fun idFromName(name: String): DurableObjectId = DurableObjectId(raw.idFromName(name))

    /** Parses the result of [DurableObjectId.toString]. */
    public fun idFromString(id: String): DurableObjectId = DurableObjectId(raw.idFromString(id))

    public fun newUniqueId(jurisdiction: String? = null): DurableObjectId =
        DurableObjectId(raw.newUniqueId(jsObject("jurisdiction" to jurisdiction)))

    /** This namespace restricted to objects that stay in [jurisdiction], such as `eu`. */
    public fun jurisdiction(jurisdiction: String): DurableObjectNamespace =
        DurableObjectNamespace(raw.jurisdiction(jurisdiction))
}

public class DurableObjectId internal constructor(internal val raw: dynamic) {
    /** The name the id was created from, if any. */
    public val name: String? get() = raw.name.unsafeCast<String?>()

    override fun toString(): String = raw.toString().unsafeCast<String>()
    override fun equals(other: Any?): Boolean =
        other is DurableObjectId && raw.equals(other.raw).unsafeCast<Boolean>()
    override fun hashCode(): Int = toString().hashCode()
}

/** A remote reference to a Durable Object. Call it with [fetch] or [rpc]. */
public class DurableObjectStub internal constructor(raw: dynamic) : Fetcher(raw) {
    public val id: DurableObjectId get() = DurableObjectId(raw.id)
}

/** What the runtime gives a [DurableObject]. */
public external interface DurableObjectState

public val DurableObjectState.id: DurableObjectId get() = DurableObjectId(asDynamic().id)

public val DurableObjectState.storage: DurableObjectStorage get() = DurableObjectStorage(asDynamic().storage)

/** The container attached to the object, or null if none is configured. */
public val DurableObjectState.container: Container?
    get() = asDynamic().container.unsafeCast<Any?>()?.let { Container(it) }

public fun DurableObjectState.waitUntil(block: suspend CoroutineScope.() -> Unit) {
    asDynamic().waitUntil(eventPromise(block))
}

/**
 * Runs [block] while no other event is delivered. Use [initialize] in the constructor. If [block]
 * throws, the object is reset.
 */
public suspend fun <T> DurableObjectState.blockConcurrencyWhile(block: suspend CoroutineScope.() -> T): T =
    awaitJs(asDynamic().blockConcurrencyWhile { workerPromise(block) })

/** Runs [block] from the object's constructor, holding back all events until it completes. */
public fun DurableObjectState.initialize(block: suspend CoroutineScope.() -> Unit) {
    asDynamic().blockConcurrencyWhile { eventPromise(block) }.catch { error: dynamic -> console.error(error) }
}

/** Accepts [socket] so that the object can be evicted from memory while the connection stays open. */
public fun DurableObjectState.acceptWebSocket(socket: WebSocket, vararg tags: String) {
    asDynamic().acceptWebSocket(socket.raw, tags)
}

/** The open sockets accepted with [acceptWebSocket], or only those with [tag]. */
public fun DurableObjectState.webSockets(tag: String? = null): List<WebSocket> =
    asDynamic().getWebSockets(tag ?: undefined).unsafeCast<Array<JsWebSocket>>().map(::WebSocket)

public fun DurableObjectState.tags(socket: WebSocket): List<String> =
    asDynamic().getTags(socket.raw).unsafeCast<Array<String>>().toList()

/** A message to answer without waking the object up, such as `"ping"` with `"pong"`. */
public var DurableObjectState.webSocketAutoResponse: WebSocketAutoResponse?
    get() = asDynamic().getWebSocketAutoResponse().unsafeCast<JsAutoResponse?>()
        ?.let { WebSocketAutoResponse(it.request, it.response) }
    set(value) {
        asDynamic().setWebSocketAutoResponse(value?.let { JsAutoResponse(it.request, it.response) } ?: undefined)
    }

public data class WebSocketAutoResponse(val request: String, val response: String)

@JsName("WebSocketRequestResponsePair")
private external class JsAutoResponse(request: String, response: String) {
    val request: String
    val response: String
}

/** The key-value operations of [DurableObjectStorage] and [DurableObjectTransaction]. */
public abstract class DurableObjectOperations internal constructor(internal val raw: dynamic) {
    /**
     * The value of [key], or null. [allowConcurrency] lets other events in while reading, and
     * [noCache] keeps the value out of the in-memory cache.
     */
    public suspend inline fun <reified T : Any> get(
        key: String, allowConcurrency: Boolean = false, noCache: Boolean = false,
    ): T? = get(serializer<T>(), key, allowConcurrency, noCache)

    /** The values of those [keys] that exist. */
    public suspend inline fun <reified T> getAll(
        keys: List<String>, allowConcurrency: Boolean = false, noCache: Boolean = false,
    ): Map<String, T> = getAll(serializer<T>(), keys, allowConcurrency, noCache)

    public suspend inline fun <reified T : Any> put(key: String, value: T): Unit =
        putRaw(key, encodeStored(serializer<T>(), value))

    /** Stores all [entries] atomically. */
    public suspend inline fun <reified T : Any> putAll(entries: Map<String, T>): Unit =
        putAllRaw(entries.mapValues { encodeStored(serializer<T>(), it.value) })

    /** Stores a JavaScript value, which can be anything structured clone supports. */
    public suspend fun putRaw(key: String, value: dynamic) { awaitJs<Unit>(raw.put(key, value)) }

    /** The JavaScript value of [key], or undefined. */
    public suspend fun getRaw(key: String): dynamic = awaitJs<dynamic>(raw.get(key))

    /** Deletes [key] and returns whether it existed. */
    public suspend fun delete(key: String): Boolean = awaitJs(raw.delete(key))

    /** Deletes all [keys] and returns how many existed. */
    public suspend fun delete(keys: List<String>): Int = awaitJs(raw.delete(keys.toTypedArray()))

    /** Entries in ascending order of their keys, or descending if [reverse]. */
    public suspend inline fun <reified T> list(
        prefix: String? = null,
        /** Inclusive. */
        start: String? = null,
        /** Exclusive. */
        startAfter: String? = null,
        /** Exclusive. */
        end: String? = null,
        reverse: Boolean = false,
        limit: Int? = null,
        allowConcurrency: Boolean = false,
        noCache: Boolean = false,
    ): Map<String, T> =
        list(serializer<T>(), prefix, start, startAfter, end, reverse, limit, allowConcurrency, noCache)

    public suspend fun getAlarm(allowConcurrency: Boolean = false): Instant? =
        awaitJs<Double?>(raw.getAlarm(jsObject("allowConcurrency" to allowConcurrency)))?.let { Instant.fromEpochMilliseconds(it.toLong()) }

    /** Schedules [DurableObject.alarm], replacing any alarm already set. */
    public suspend fun setAlarm(time: Instant, allowConcurrency: Boolean = false, allowUnconfirmed: Boolean = false) {
        val options = jsObject("allowConcurrency" to allowConcurrency, "allowUnconfirmed" to allowUnconfirmed)
        awaitJs<Unit>(raw.setAlarm(time.toEpochMilliseconds().toDouble(), options))
    }

    public suspend fun setAlarm(delay: Duration): Unit = setAlarm(Clock.System.now() + delay)

    public suspend fun deleteAlarm(allowConcurrency: Boolean = false, allowUnconfirmed: Boolean = false) {
        val options = jsObject("allowConcurrency" to allowConcurrency, "allowUnconfirmed" to allowUnconfirmed)
        awaitJs<Unit>(raw.deleteAlarm(options))
    }

    @PublishedApi
    internal suspend fun <T : Any> get(
        serializer: KSerializer<T>, key: String, allowConcurrency: Boolean, noCache: Boolean,
    ): T? {
        val value = awaitJs<dynamic>(raw.get(key, getOptions(allowConcurrency, noCache)))
        return if (value == null) null else decodeStored(serializer, value)
    }

    @PublishedApi
    internal suspend fun <T> getAll(
        serializer: KSerializer<T>, keys: List<String>, allowConcurrency: Boolean, noCache: Boolean,
    ): Map<String, T> = jsMapToMap(
        awaitJs<dynamic>(raw.get(keys.toTypedArray(), getOptions(allowConcurrency, noCache))),
    ) { decodeStored(serializer, it) }

    /** Stores several JavaScript values atomically. See [putRaw]. */
    public suspend fun putAllRaw(entries: Map<String, Any?>) { awaitJs<Unit>(raw.put(entries.toJsObject())) }

    @PublishedApi
    internal suspend fun <T> list(
        serializer: KSerializer<T>,
        prefix: String?, start: String?, startAfter: String?, end: String?, reverse: Boolean, limit: Int?,
        allowConcurrency: Boolean, noCache: Boolean,
    ): Map<String, T> {
        val options = jsObject(
            "prefix" to prefix, "start" to start, "startAfter" to startAfter, "end" to end,
            "reverse" to reverse, "limit" to limit, "allowConcurrency" to allowConcurrency, "noCache" to noCache,
        )
        return jsMapToMap(awaitJs<dynamic>(raw.list(options))) { decodeStored(serializer, it) }
    }

    private fun getOptions(allowConcurrency: Boolean, noCache: Boolean): dynamic =
        jsObject("allowConcurrency" to allowConcurrency, "noCache" to noCache)
}

/** The private, durable storage of an object. */
public class DurableObjectStorage internal constructor(raw: dynamic) : DurableObjectOperations(raw) {
    /** The object's SQLite database. Needs `new_sqlite_classes` in the wrangler configuration. */
    public val sql: SqlStorage get() = SqlStorage(raw.sql)

    public suspend fun deleteAll() { awaitJs<Unit>(raw.deleteAll()) }

    /** Runs [block] atomically: if it throws or calls `rollback()`, none of its writes take effect. */
    public suspend fun <T> transaction(block: suspend (DurableObjectTransaction) -> T): T =
        awaitJs(raw.transaction { txn: dynamic -> workerPromise { block(DurableObjectTransaction(txn)) } })

    /** Runs SQL statements atomically. Only for SQLite-backed objects. */
    public fun <T> transactionSync(block: () -> T): T = raw.transactionSync(block).unsafeCast<T>()

    /** Waits until all writes so far are durable. */
    public suspend fun sync() { awaitJs<Unit>(raw.sync()) }
}

public class DurableObjectTransaction internal constructor(raw: dynamic) : DurableObjectOperations(raw) {
    public fun rollback() { raw.rollback() }
}
