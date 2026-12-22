// Ported to Kotlin from the test Worker of https://github.com/cloudflare/workers-rs, licensed under Apache-2.0.

import dev.gwunderlabs.workerkt.*
import kotlin.js.Date
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.selects.select
import kotlinx.serialization.Serializable
import kotlin.experimental.xor

@Serializable
data class ApiData(val userId: Int, val title: String, val completed: Boolean)

@Serializable
data class ObjectVariable(val foo: Int, val bar: String)

@Serializable
data class User(val id: String, val timestamp: Long, val date_from_int: String, val date_from_str: String)

@Serializable
data class FileSize(val name: String, val size: Int)

@Serializable
data class Key(val name: String)

@Serializable
data class Keys(val keys: List<Key>)

private val date = Regex("""^\d{4}-\d{2}-\d{2}$""")

// Top-level code runs when the Worker starts.
private val started = true

fun Router.requestRoutes() {
    val describe: RouteHandler = {
        val cf = request.cf
        Response.text("req at: ${request.path}, located at: ${cf?.latitude}, ${cf?.longitude}, within: ${cf?.region}")
    }
    get("/request", describe)
    get("/async-request", describe)
    get("/cf/timezone-name") { Response.text(request.cf!!.timezone ?: "none") }

    val testData: RouteHandler = {
        if (date.matches("2014-01-01")) Response.text("data ok") else Response.error("bad match", 500)
    }
    get("/test-data", testData)
    post("/nonsense-repeat", testData)

    post("/xor/:num") {
        val num = param("num").toUByte().toByte()
        Response.stream(request.body!!.asFlow().map { chunk -> ByteArray(chunk.size) { chunk[it] xor num } })
    }
    post("/headers") {
        val headers = headersOf(*request.headers.entries().toTypedArray(), "Hello" to "World!")
        Response(Body.text("returned your headers to you."), headers = headers)
    }
    post("/is-secret") { Response.text(env.variable(request.formData().field("secret")!!)) }
    post("/formdata-file-size") {
        val file = request.formData().file("file") ?: throw HttpException(400, "Bad Request")
        val bytes = file.bytes()
        val digest = DigestStream(DigestAlgorithm.SHA512)
        digest.write(bytes)
        val kv = env.kv("FILE_SIZES")
        kv.put(digest.finish().toHexString(), Body.json(FileSize(file.name, bytes.size)))
        Response.json(kv.list().keys.map { Key(it.name) })
    }
    get("/formdata-file-size/:hash") {
        Response.json(env.kv("FILE_SIZES").getJson<FileSize>(param("hash")) ?: throw HttpException(404, "Not Found"))
    }

    get("/user/:id/test") { Response.text("TEST user id: ${param("id")}") }
    get("/user/:id") {
        val text = "Wed Jan 14 1980 23:56:07 GMT-0700 (Mountain Standard Time)"
        Response.json(User(param("id"), Date.now().toLong(), Date(1_234_567_890).toString(), Date(text).toString()))
    }
    post("/account/:id/zones") { Response.text("Create new zone for Account: ${param("id")}") }
    get("/account/:id/zones") { Response.text("Account id: ${param("id")}..... You get a zone, you get a zone!") }

    post("/async-text-echo") { Response.text(request.text()) }
    get("/secret") { Response.text(env.variable("SOME_SECRET")) }
    get("/var") { Response.text(env.variable("SOME_VARIABLE")) }
    get("/object-var") { Response.json(env.objectVariable<ObjectVariable>("SOME_OBJECT_VARIABLE")) }
    get("/bytes") { Response.bytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7)) }
    post("/api-data") {
        val data = request.json<ApiData>()
        Response.json(data.copy(title = data.title.reversed()))
    }
    get("/status/:code") { Response.text("You set the status code!", param("code").toInt()) }

    for (path in listOf("/", "/async")) for (method in listOf("PUT", "PATCH", "DELETE", "HEAD")) {
        on(method, path) { Response.text("Ok: ${request.method}").withHeader("x-testing", "123") }
    }

    get("/redirect-default") { Response.redirect("https://example.com/") }
    get("/redirect-307") { Response.redirect("https://example.com/", 307) }
    get("/now") { Response.text(Date().toString()) }
    get("/custom-response-body") { Response.bytes("hello".encodeToByteArray()) }
    get("/http-exact-length") { Response.text("exact-length") }
    get("/init-called") { Response.text("$started") }

    get("/wait/:delay") {
        delay(param("delay").toInt().milliseconds)
        Response.text("Waited!\n")
    }
    get("/delay-race") {
        val winner = coroutineScope {
            val short = async { delay(50.milliseconds) }
            val long = async { delay(300.milliseconds) }
            select {
                short.onAwait { "short" }
                long.onAwait { "long" }
            }.also { long.cancel() }
        }
        Response.text(winner)
    }
    get("/request-signal") {
        val signal = Request("https://example.com", signal = AbortSignal.abort("stop")).signal
        Response.text(
            "incoming aborted: ${request.signal.aborted}, constructed aborted: ${signal.aborted}, reason: ${signal.reason}",
        )
    }

    get("/cloned") { sameText(Response.text("Hello")) }
    get("/cloned-stream") {
        sameText(
            Response.stream(
                flow {
                    repeat(10) {
                        delay(100.milliseconds)
                        emit("$it".encodeToByteArray())
                    }
                },
            ),
        )
    }

    get("/js_snippets/now") { Response.text("now: ${js("performance.now()")}") }
    get("/js_snippets/log") {
        js("console.log('first log:', 'test')")
        Response.text("OK")
    }
}

private suspend fun sameText(response: Response): Response {
    val clone = response.clone()
    return Response.text("${response.text() == clone.text()}")
}

@Serializable
private data class TestCf(val foo: String)

fun Router.fetchRoutes() {
    val todo = "https://jsonplaceholder.typicode.com/todos/1"
    get("/fetch") {
        val statuses = listOf(Request("https://example.com", "POST").send(), fetch("https://example.com")).map { it.status }
        Response.text("received responses with codes $statuses")
    }
    get("/fetch_json") {
        val data = fetch(todo).json<ApiData>()
        Response.text("API Returned user: ${data.userId} with title: ${data.title} and completed: ${data.completed}")
    }
    get("/proxy_request/*url") { fetch(request.path.removePrefix("/proxy_request/")) }
    get("/request-init-fetch") { Request("https://cloudflare.com").send() }
    get("/cloned-fetch") { sameText(fetch(todo)) }
    get("/cloned-response") {
        val response = Response(bodyIsEncoded = true, cf = jsonOf(TestCf("bar")))
        val clone = response.clone()
        checked("true") {
            expect(TestCf("bar"), response.cf())
            expect(TestCf("bar"), clone.cf())
        }
    }
    get("/cancelled-fetch") {
        val controller = AbortController()
        coroutineScope {
            val response = async(start = CoroutineStart.UNDISPATCHED) {
                try {
                    fetch("https://cloudflare.com", signal = controller.signal)
                } catch (e: Throwable) {
                    Response.text(e.toString())
                }
            }
            controller.abort()
            response.await()
        }
    }
    get("/fetch-timeout") {
        val controller = AbortController()
        coroutineScope {
            val response = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { fetch("https://miniflare.mocks/delay", signal = controller.signal).text() }
            }
            delay(100.milliseconds)
            controller.abort()
            check("AbortError" in response.await().exceptionOrNull().toString())
        }
        Response.text("Cancelled")
    }

    val url = "https://any/path"
    get("/remote-by-request") { env.service("remote").fetch(request) }
    get("/remote-by-path") { env.service("remote").fetch(url, "POST") }
    get("/asset/:name") { env.assets("ASSETS").fetch("https://dummyurl.com/${param("name")}") }
}

@Serializable
private data class Timestamp(val timestamp: Long)

private fun timestamp() = Response.json(Timestamp(Date.now().toLong())).withHeader("cache-control", "s-maxage=10")

fun Router.cacheRoutes() {
    get("/cache-example") { cached { timestamp() } }
    get("/cache-stream") {
        cached {
            val chunks = flow {
                repeat((0..9).random()) {
                    delay(50.milliseconds)
                    emit("Hello, world!\n".encodeToByteArray())
                }
            }
            Response.stream(chunks).withHeader("cache-control", "s-maxage=10")
        }
    }
    get("/cache-api/get/:key") { Cache.default.get("https://${param("key")}") ?: Response.text("cache miss") }
    put("/cache-api/put/:key") { timestamp().also { Cache.default.put("https://${param("key")}", it.clone()) } }
    post("/cache-api/delete/:key") {
        val deleted = Cache.default.delete("https://${param("key")}")
        Response.text(if (deleted) "\"Success\"" else "\"ResponseNotFound\"")
    }
}

private suspend fun RouteContext.cached(create: () -> Response): Response =
    Cache.default.get(request.url.href) ?: create().also { Cache.default.put(request.url.href, it.clone()) }

fun Router.webSocketRoutes() {
    get("/websocket") {
        val (client, server) = WebSocketPair()
        val events = server.events()
        server.accept()
        ctx.waitUntil {
            events.collect { event ->
                when (event) {
                    is WebSocketMessage.Text -> server.send(event.text)
                    is WebSocketMessage.Binary -> {}
                    is WebSocketClose -> {
                        runCatching { server.close(1000) }
                        env.kv("SOME_NAMESPACE").put("got-close-event", "true")
                    }
                }
            }
        }
        Response.webSocket(client)
    }
    get("/got-close-event") { Response.text(env.kv("SOME_NAMESPACE").get("got-close-event") ?: "false") }
}

private var connections = 0

private suspend fun Socket.readExactly(count: Int): String {
    var received = byteArrayOf()
    while (received.size < count) received += read() ?: error("The connection ended early")
    return received.decodeToString()
}

suspend fun answer(socket: Socket) {
    val count = ++connections
    when (val request = socket.readExactly(4)) {
        "fail" -> error("connect handler failed")
        "stat" -> socket.write("$count")
        else -> socket.write(request)
    }
}

fun Router.socketRoutes() {
    get("/socket/failed") {
        val failure = runCatching { connect("127.0.0.1", 25000).opened() }.exceptionOrNull()
        Response.text((failure ?: error("Socket should have failed to open.")).toString())
    }
    get("/socket/read") {
        val socket = connect("127.0.0.1", 8080)
        socket.opened()
        socket.write("ping")
        expect("ping", socket.readExactly(4))
        socket.close()
        socket.closed()
        Response.text("success")
    }
    get("/socket/drop") {
        // Rust closes a socket that goes out of scope. In Kotlin that is what use { } is for.
        connect("127.0.0.1", 8081).use { it.opened() }
        val query = connect("127.0.0.1", 8081)
        query.opened()
        query.write("?")
        Response.text(query.readable.text())
    }
}

private val parkTimeout = 5.seconds
private var parked: kotlinx.coroutines.CompletableDeferred<Unit>? = null
private var stashed: Span? = null

@Serializable
private data class SyncSpans(
    val value: Int, val calls: Int, val outer_active: Boolean, val inner_active: Boolean,
    val manual_active_before: Boolean, val manual_active_in_scope: Boolean, val root_restored: Boolean,
)

@Serializable
private data class AsyncSpans(
    val before: Boolean, val after: Boolean, val nested: Boolean, val value: Int, val root_restored: Boolean,
)

@Serializable
private data class ConcurrentSpans(val a: List<Boolean>, val b: List<Boolean>)

@Serializable
private data class ForeignSpan(val value: Int, val traced: Boolean)

private val Span.isActive get() = activeSpan() == this

fun Router.tracingRoutes() {
    get("/tracing/spans") {
        val root = activeSpan()!!
        var calls = 0
        var outerActive = false
        var innerActive = false
        val value = withSpanSync("outer") { outer ->
            calls++
            outer.setAttribute("kind", "sync").setAttribute("count", 7).setAttribute("ratio", 0.5).setAttribute("ok", true)
            val inner = withSpanSync("inner") { innerActive = it.isActive; 21 }
            outerActive = outer.isActive
            inner * 2
        }
        val manual = startSpan("manual")
        val before = manual.isActive
        val inScope = manual.use { it.isActive }
        manual.recordException(IllegalStateException("an exception"))
        manual.updateName("manual-renamed").setStatus(SpanStatus.Error("failed"))
        manual.context
        manual.end()
        manual.end()
        manual.setAttribute("after_end", true)
        Response.json(SyncSpans(value, calls, outerActive, innerActive, before, inScope, root.isActive))
    }
    get("/tracing/async-spans") {
        val root = activeSpan()!!
        val result = withSpan("async-outer") { span ->
            val before = span.isActive
            delay(5.milliseconds)
            val after = span.isActive
            val nested = withSpan("async-inner") { inner ->
                delay(1.milliseconds)
                inner.isActive
            }
            AsyncSpans(before, after && span.isActive, nested, "borrowed".length, false)
        }
        Response.json(result.copy(root_restored = root.isActive))
    }
    get("/tracing/concurrent-spans") {
        suspend fun task(name: String, ms: Int) = withSpan(name) { span ->
            listOf(span.isActive) + List(3) {
                delay(ms.milliseconds)
                span.isActive
            }
        }
        coroutineScope {
            val a = async { task("task-a", 3) }
            val b = async { task("task-b", 7) }
            Response.json(ConcurrentSpans(a.await(), b.await()))
        }
    }
    get("/tracing/stash-span") {
        stashed = startSpan("stashed")
        Response.text("stashed")
    }
    get("/tracing/foreign-span") {
        val span = stashed!!
        stashed = null
        val value = span.use { 42 }
        span.setAttribute("foreign", true).updateName("foreign").setStatus(SpanStatus.Ok)
        span.recordException(IllegalStateException("foreign"))
        val traced = span.isTraced
        span.context
        span.end()
        Response.json(ForeignSpan(value, traced))
    }
    get("/tracing/park") {
        val signal = kotlinx.coroutines.CompletableDeferred<Unit>().also { parked = it }
        val woken = kotlinx.coroutines.withTimeoutOrNull(parkTimeout) { signal.await() } != null
        if (woken) Response.empty(200) else Response.error("not woken", 504)
    }
    get("/tracing/wake-parked") {
        val signal = parked ?: throw HttpException(404, "nothing parked")
        parked = null
        signal.complete(Unit)
        Response.text("woken")
    }
}
