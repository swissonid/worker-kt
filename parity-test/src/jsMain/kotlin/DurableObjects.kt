// Ported to Kotlin from the test Worker of https://github.com/cloudflare/workers-rs, licensed under Apache-2.0.

import dev.gwunderlabs.workerkt.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@JsExport
class MyClass(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    private var number = 0
    private val nameInConstructor = ctx.id.name
    private var initRuns = 0
    private var limit = 0L

    init {
        ctx.initialize {
            initRuns++
            delay(200.milliseconds)
            val stored = ctx.storage.get<Long>("limit") ?: 100
            ctx.storage.put("init_probe", stored)
            limit = stored
        }
    }

    override suspend fun fetch(request: Request): Response = when (request.path) {
        "/hello" -> Response.text("Hello from ${ctx.id.name ?: "unknown"}!")
        "/ctor-name" -> Response.text("Hello from ${nameInConstructor ?: "unknown"}!")
        "/limit" -> Response.text("limit:$limit:$initRuns")
        "/get-options" -> {
            val storage = ctx.storage
            storage.put("opt_one", 1)
            storage.put("opt_two", "two")
            val one = storage.get<Int>("opt_one", allowConcurrency = true, noCache = true)
            val missing = storage.get<Int>("opt_missing", allowConcurrency = true, noCache = true)
            val default = storage.get<Int>("opt_one")
            val many = storage.getAll<kotlinx.serialization.json.JsonPrimitive>(
                listOf("opt_one", "opt_two"), allowConcurrency = true, noCache = true,
            )
            storage.delete(listOf("opt_one", "opt_two"))
            Response.text("${rust(one)}:${rust(missing)}:${rust(default)}:${many.size}:${many.getValue("opt_two").content}")
        }
        "/block-concurrency" -> {
            val count = ctx.blockConcurrencyWhile {
                val next = (ctx.storage.get<Int>("bcw_count") ?: 0) + 1
                ctx.storage.put("bcw_count", next)
                next
            }
            Response.text("$count")
        }
        "/block-concurrency-errors-as-values" -> {
            val calls = ++number
            val outcome = ctx.blockConcurrencyWhile {
                ctx.storage.get<Int>("bcw_count")
                Result.failure<String>(IllegalStateException("simulated transient failure"))
            }
            Response.text(outcome.fold({ "ok:$it:$calls" }, { "err:${it.message}:$calls" }))
        }
        "/block-concurrency-reset-count" -> Response.text("${++number}")
        "/block-concurrency-reset-trigger" -> {
            ctx.blockConcurrencyWhile { error("intentional reset") }
        }
        else -> Response.error("Not Found", 404)
    }
}

/** Formats an optional value like Rust does, which the tests expect. */
fun rust(value: Any?) = if (value == null) "None" else "Some($value)"

@JsExport
class Counter(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    private var unstoredCount = 0

    private suspend fun increase(): Int {
        val count = (ctx.storage.get<Int>("count") ?: 0) + 10
        ctx.storage.put("count", count)
        return count
    }

    override suspend fun fetch(request: Request): Response {
        if (request.path == "/ws") {
            val (client, server) = WebSocketPair()
            ctx.acceptWebSocket(server)
            server.serializeAttachment("hello")
            return Response.webSocket(client)
        }
        return Response.text(
            "[durable_object]: self.count: ${increase()}, self.unstored_count: ${++unstoredCount}, " +
                "secret value: ${env.variable("SOME_SECRET")}",
        )
    }

    override suspend fun webSocketMessage(socket: WebSocket, message: WebSocketMessage) {
        expect("hello", socket.deserializeAttachment<String>())
        socket.send("${increase()}")
    }
}

@JsExport
class AlarmObject(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    override suspend fun fetch(request: Request): Response {
        if (request.path == "/alarm-options") return alarmOptions()
        ctx.storage.setAlarm(100.milliseconds)
        return Response.text("${ctx.storage.get<Boolean>("alarmed") ?: false}")
    }

    override suspend fun alarm(info: AlarmInfo) { ctx.storage.put("alarmed", true) }

    private suspend fun alarmOptions(): Response {
        // Records what the library passes to the runtime, which ignores options it does not know.
        val sent = mutableMapOf<String, String>()
        val raw = ctx.asDynamic().storage
        val recorder = js("({})")
        for (name in listOf("getAlarm", "setAlarm", "deleteAlarm")) recorder[name] = { first: dynamic, second: dynamic ->
            sent[name] = JSON.stringify((if (name == "setAlarm") second else first).unsafeCast<Any>())
            raw[name](first, second)
        }
        val state = js("({})")
        state.storage = recorder
        val storage = state.unsafeCast<DurableObjectState>().storage

        val time = kotlin.time.Clock.System.now() + 60.seconds
        storage.setAlarm(time, allowConcurrency = true, allowUnconfirmed = true)
        val scheduled = storage.getAlarm(allowConcurrency = true) != null
        storage.deleteAlarm(allowConcurrency = true, allowUnconfirmed = true)
        val afterDelete = storage.getAlarm(allowConcurrency = true)
        expect(sent["setAlarm"], sent["deleteAlarm"])
        return Response.text("$scheduled:${rust(afterDelete)}:${sent["getAlarm"]}:${sent["setAlarm"]}")
    }
}

@JsExport
class PutRawTestObject(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    override suspend fun fetch(request: Request): Response {
        val storage = ctx.storage
        storage.putRaw("bytes", js("new Uint8Array([49, 50, 51])"))
        expect("123", storage.get<ByteArray>("bytes")!!.decodeToString())
        expect(true, storage.delete("bytes"))
        storage.putAllRaw(mapOf("foo" to js("new Uint8Array([98, 97, 114])")))
        expect("bar", storage.get<ByteArray>("foo")!!.decodeToString())
        // A ByteArray is stored in the same efficient form.
        storage.put("foo", "bar".encodeToByteArray())
        expect("[object Uint8Array]", js("Object").prototype.toString.call(storage.getRaw("foo")).unsafeCast<String>())
        return Response.text("ok")
    }
}

@JsExport
class AutoResponseObject(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    override suspend fun fetch(request: Request): Response {
        if (request.path == "/set") ctx.webSocketAutoResponse = WebSocketAutoResponse("ping", "pong")
        return Response.text(ctx.webSocketAutoResponse?.let { "${it.request}:${it.response}" } ?: "none")
    }
}

@JsExport
class EchoContainer(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    private val container get() = ctx.container!!

    init {
        ctx.initialize {
            if (!container.running) container.start(image = container.images["base"])
            var failure: Throwable? = null
            repeat(60) {
                try {
                    // Not /ping as in Rust, because it answers without a body, after which the next request
                    // fails: https://github.com/cloudflare/workerd/issues/7597
                    val ready = container.port(8080).fetch("http://container/echo", "POST", body = Body.text("ready"))
                    expect("ready", ready.text())
                    return@initialize
                } catch (e: Throwable) {
                    failure = e
                    delay(300.milliseconds)
                }
            }
            error("The container did not start: $failure")
        }
    }

    override suspend fun fetch(request: Request): Response =
        if (request.path == "/lifecycle") lifecycle() else container.port(8080).fetch(request)

    @Serializable
    private class Lifecycle(
        val signalled: String, val runningAfterSignal: Boolean, val destroyed: String, val runningAfterDestroy: Boolean,
    )

    private suspend fun lifecycle(): Response = coroutineScope {
        suspend fun endBy(action: suspend () -> Unit): String {
            val end = async(start = CoroutineStart.UNDISPATCHED) { runCatching { container.waitForExit() } }
            action()
            return end.await().exceptionOrNull().toString()
        }
        val signalled = endBy { container.signal(9) }
        val runningAfterSignal = container.running
        container.start(image = container.images["base"])
        val destroyed = endBy { container.destroy("no longer needed") }
        Response.json(Lifecycle(signalled, runningAfterSignal, destroyed, container.running))
    }
}

fun Router.durableObjectRoutes() {
    fun forward(route: String, binding: String, name: String, path: String) = get(route) {
        env.durableObject(binding).getByName(name).fetch("https://fake-host$path")
    }
    get("/durable/hello") {
        val counters = env.durableObject("MY_CLASS")
        counters.get(counters.idFromName("my-durable-object")).fetch("https://fake-host/hello")
    }
    forward("/durable/ctor-name", "MY_CLASS", "my-durable-object", "/ctor-name")
    get("/durable/hello-unique") {
        val namespace = env.durableObject("MY_CLASS")
        namespace.get(namespace.newUniqueId()).fetch("https://fake-host/hello")
    }
    forward("/durable/get-by-name", "MY_CLASS", "my-durable-object", "/hello")
    get("/durable/get-by-name-with-location-hint") {
        env.durableObject("MY_CLASS").getByName("my-durable-object", "enam").fetch("https://fake-host/hello")
    }
    forward("/durable/get-options", "MY_CLASS", "get-options", "/get-options")
    forward("/durable/constructor-init", "MY_CLASS", "constructor-init", "/limit")
    forward("/durable/block-concurrency", "MY_CLASS", "block-concurrency", "/block-concurrency")
    for (path in listOf("reset-count", "reset-trigger")) {
        forward("/durable/block-concurrency-$path", "MY_CLASS", "reset", "/block-concurrency-$path")
    }
    "block-concurrency-errors-as-values".let { forward("/durable/$it", "MY_CLASS", it, "/$it") }
    forward("/durable/alarm", "ALARM", "alarm", "/alarm")
    forward("/durable/alarm-options", "ALARM", "alarm-options", "/alarm-options")
    get("/durable/put-raw") {
        val namespace = env.durableObject("PUT_RAW_TEST_OBJECT")
        namespace.get(namespace.newUniqueId()).fetch(request)
    }
    get("/durable/auto-response") {
        val stub = env.durableObject("AUTO").getByName("singleton")
        stub.fetch("https://fake-host/set")
        stub.fetch("https://fake-host/get")
    }
    get("/durable/:id") { env.durableObject("COUNTER").getByName("A").fetch("https://fake-host/") }

    get("/durable/websocket") {
        val (client, server) = WebSocketPair()
        val fromClient = server.events()
        server.accept()
        val upgrade = headersOf("upgrade" to "websocket")
        val stub = env.durableObject("COUNTER").getByName("A")
        val durable = stub.fetch("https://fake-host/ws", headers = upgrade).webSocket!!
        val fromDurable = durable.events()
        durable.accept()
        ctx.waitUntil {
            launch { fromClient.collect { relay(it, durable, "client closed") } }
            launch { fromDurable.collect { relay(it, server, "durable closed") } }
        }
        Response.webSocket(client)
    }

    post("/container/echo") {
        env.durableObject("ECHO_CONTAINER").getByName("my-container")
            .fetch("http://container/echo", "POST", body = Body.text(request.text()))
    }
    get("/container/lifecycle") {
        env.durableObject("ECHO_CONTAINER").getByName("lifecycle").fetch("http://container/lifecycle")
    }
    get("/container/ws") {
        env.durableObject("ECHO_CONTAINER").getByName("my-container")
            .fetch("http://container/ws", headers = headersOf("upgrade" to "websocket"))
    }
}

private fun relay(event: WebSocketEvent, to: WebSocket, closed: String) {
    when (event) {
        is WebSocketMessage.Text -> to.send(event.text)
        is WebSocketMessage.Binary -> to.send(event.bytes)
        is WebSocketClose -> runCatching { to.close(1000, closed) }
    }
}

@JsExport
class SqlCounter(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    private val sql = ctx.storage.sql

    init { sql.exec("CREATE TABLE IF NOT EXISTS counter(value INTEGER);") }

    @Serializable
    private class Row(val value: Long)

    override suspend fun fetch(request: Request): Response {
        if ("/set-large/" in request.path) {
            val value = request.path.substringAfter("/set-large/").toLong()
            sql.exec("DELETE FROM counter;")
            try {
                sql.exec("INSERT INTO counter(value) VALUES (?);", value)
            } catch (e: IllegalArgumentException) {
                return Response.text(
                    "Error: Cannot store value $value - ${e.message} JavaScript safe range is ±9007199254740991",
                )
            }
            expect(value, sql.exec("SELECT value FROM counter").one<Row>().value)
            return Response.text("Successfully stored large value: $value")
        }
        val next = (sql.exec("SELECT value FROM counter LIMIT 1;").toList<Row>().firstOrNull()?.value ?: 0) + 1
        sql.exec("DELETE FROM counter;")
        sql.exec("INSERT INTO counter(value) VALUES (?);", next)
        return Response.text("SQL counter is now $next")
    }
}

@JsExport
class SqlIterator(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    private val sql = ctx.storage.sql

    init {
        sql.exec("CREATE TABLE IF NOT EXISTS products(id INTEGER PRIMARY KEY, name TEXT, price REAL, in_stock INTEGER);")
        sql.exec("CREATE TABLE IF NOT EXISTS blob_data(id INTEGER PRIMARY KEY, name TEXT, data BLOB);")
        if (sql.exec("SELECT * FROM products").rawSequence().none()) {
            fun add(name: String, price: Double, inStock: Boolean) =
                sql.exec("INSERT INTO products(name, price, in_stock) VALUES (?, ?, ?);", name, price, inStock)
            add("Laptop", 999.99, true)
            add("Mouse", 29.99, true)
            add("Keyboard", 79.99, false)
            add("Monitor", 299.99, true)
            add("Headphones", 149.99, false)

            addBlob("binary_data", byteArrayOf(0, 1, 2, 3, -1, -2))
            addBlob("empty_blob", byteArrayOf())
            addBlob("text_as_blob", "Hello, World!".encodeToByteArray())
            addBlob("large_blob", ByteArray(1000) { it.toByte() })
        }
    }

    private fun addBlob(name: String, data: ByteArray) =
        sql.exec("INSERT INTO blob_data(name, data) VALUES (?, ?);", name, data)

    @Serializable
    private class Product(val id: Int, val name: String, val price: Double, val in_stock: Boolean)

    @Serializable
    private class BadProduct(val id: String, val name: String)

    @Serializable
    private class BlobData(val id: Int, val name: String, val data: ByteArray)

    override suspend fun fetch(request: Request): Response = when (request.path) {
        "/next" -> lines("next() iterator results:") {
            for (product in products().asSequence<Product>()) {
                add("Product ${product.id}: ${product.name} - $${product.price} (in stock: ${product.in_stock})")
            }
        }
        "/raw" -> lines("raw() iterator results:") { addRows(products()) }
        "/next-invalid" -> lines("next-invalid() iterator results:") {
            val rows = products().asSequence<BadProduct>().iterator()
            while (rows.hasNext()) {
                try {
                    add("BadProduct ${rows.next().id}")
                } catch (e: Exception) {
                    add("Error deserializing row: ${e.message}")
                }
            }
        }
        "/blob-next" -> lines("blob-next() iterator results:") {
            for (blob in blobs().asSequence<BlobData>()) {
                val size = blob.data.size
                val data = if (size <= 10) show(blob.data) else "${show(blob.data.copyOf(10))}...[$size bytes total]"
                add("BlobData ${blob.id}: ${blob.name} - data: $data")
            }
        }
        "/blob-raw" -> lines("blob-raw() iterator results:") { addRows(blobs()) }
        "/blob-roundtrip" -> lines("blob-roundtrip test results:") {
            val original = byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(), 0, 0xFF.toByte())
            addBlob("roundtrip_test", original)
            fun query() = sql.exec("SELECT * FROM blob_data WHERE name = ? ORDER BY id DESC LIMIT 1;", "roundtrip_test")
            add("Original data: ${show(original)}")
            val decoded = query().one<BlobData>().data
            add("next() result: ${show(decoded)}, matches_original: ${decoded.contentEquals(original)}")
            val raw = query().rawSequence().single()[2] as ByteArray
            add("raw() result: ${show(raw)}, matches_original: ${raw.contentEquals(original)}")
            sql.exec("DELETE FROM blob_data WHERE name = ?;", "roundtrip_test")
        }
        else -> Response.text(
            "SQL Iterator Test - try /next, /raw, /next-invalid, /blob-next, /blob-raw, or /blob-roundtrip endpoints",
        )
    }

    private fun products() = sql.exec("SELECT * FROM products ORDER BY id;")
    private fun blobs() = sql.exec("SELECT * FROM blob_data ORDER BY id;")

    private fun lines(title: String, block: MutableList<String>.() -> Unit) =
        Response.text((listOf(title) + buildList(block)).joinToString("\n"))

    private fun MutableList<String>.addRows(cursor: SqlCursor) {
        add("Columns: ${cursor.columnNames.joinToString()}")
        for (row in cursor.rawSequence()) add("Row: [${row.joinToString(transform = ::showValue)}]")
    }

    private fun show(bytes: ByteArray) = bytes.joinToString(prefix = "[", postfix = "]") { it.toUByte().toString() }

    /** Formats a value like Rust does, which the tests expect. */
    private fun showValue(value: Any?): String = when {
        value is String -> "String(\"$value\")"
        value is ByteArray && value.size <= 10 -> "Blob(${show(value)})"
        value is ByteArray -> "Blob(${show(value.copyOf(10))}...[${value.size} bytes])"
        value is Number && value.toDouble() % 1.0 == 0.0 -> "Integer($value)"
        value is Number -> "Float($value)"
        else -> "Null"
    }
}

fun Router.sqlRoutes() {
    for ((path, binding) in listOf("sql-counter" to "SQL_COUNTER", "sql-iterator" to "SQL_ITERATOR")) {
        get("/$path/*path") {
            val name = param("path").substringBefore("/")
            val rest = param("path").substringAfter("/", "")
            env.durableObject(binding).getByName(name).fetch("https://fake-host/$rest")
        }
    }
}
