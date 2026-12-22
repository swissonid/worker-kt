import dev.gwunderlabs.workerkt.*
import kotlin.js.Promise
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable

@Serializable
data class Item(val name: String, val count: Int = 1, val note: String? = null)

@Serializable
class Embedding(val shape: List<Int>, val data: List<List<Double>>)

@Serializable
class Prompt(val prompt: String, val stream: Boolean)

@JsExport.Default
fun app() = worker {
    exposeErrors = true

    routes {
        // Tests that only need the Worker itself: each throws if something is wrong.
        for ((name, test) in tests) get("/test/$name") {
            test(this)
            Response.text("ok")
        }

        // Tests that something outside of the Worker drives.
        post("/echo") { Response(Body.stream(request.body!!.asFlow().map { delay(5.milliseconds); it })) }
        post("/form") {
            val form = request.formData()
            val file = form.file("file")!!
            Response.json(listOf(form.field("title"), file.name, file.type, file.text(), "${form.getAll("tag").size}"))
        }
        get("/query") { Response.json(request.query<Filter>()) }
        get("/cors") { Response.text("ok").withCors(cors, request) }
        get("/websocket") {
            val (client, server) = WebSocketPair()
            val events = server.events()
            server.accept()
            ctx.waitUntil {
                events.collect { event ->
                    when (event) {
                        is WebSocketMessage.Text -> server.send("echo ${event.text}")
                        is WebSocketMessage.Binary -> server.send(event.bytes.reversedArray())
                        is WebSocketClose -> env.kv("KV").put("closed", "${event.code} ${event.reason}")
                    }
                }
            }
            Response.webSocket(client)
        }
        get("/chat/:room") { env.durableObject("CHAT").getByName(param("room")).fetch(request) }
        get("/kv/:key") { Response.json(env.kv("KV").get(param("key"))) }
        post("/queue") {
            env.queue("QUEUE").send(request.json<Item>())
            env.queue("QUEUE").sendBatch(listOf(Item("batched"), Item("retried")))
            Response.empty()
        }
        get("/tcp/:port") {
            val socket = connect("localhost", param("port").toInt())
            socket.opened()
            socket.write("hello")
            val answer = socket.read()!!.decodeToString()
            socket.close()
            socket.closed()
            Response.text(answer)
        }
        get("/starttls/:port") {
            val plain = connect("localhost", param("port").toInt(), SocketOptions(SecureTransport.STARTTLS))
            plain.write("STARTTLS")
            check(plain.read()!!.decodeToString() == "go")
            val secure = plain.startTls()
            secure.write("secret")
            Response.text(secure.read()!!.decodeToString()).also { secure.close() }
        }
        get("/hyperdrive") {
            val socket = env.hyperdrive("HYPERDRIVE").connect()
            socket.write("query")
            Response.text(socket.read()!!.decodeToString()).also { socket.close() }
        }
        get("/connect-websocket/:port") {
            val socket = connectWebSocket("ws://localhost:${param("port")}/", "chat")
            val events = socket.events()
            socket.accept()
            socket.send("hello")
            val answer = events.first() as WebSocketMessage.Text
            socket.close()
            Response.text(answer.text)
        }
        get("/spans") {
            withSpan("outer") { outer ->
                outer.setAttribute("text", "a").setAttribute("number", 1.5).setAttribute("flag", true)
                delay(5.milliseconds)
                withSpan("inner") { delay(5.milliseconds); env.kv("KV").get("x") }
                withSpanSync("sync") { it.setStatus(SpanStatus.Error("failed")) }
                coroutineScope {
                    for (name in listOf("a", "b")) launch {
                        withSpan("concurrent-$name") {
                            delay(5.milliseconds)
                            withSpan("child-$name") { delay(5.milliseconds) }
                        }
                    }
                }
                val manual = startSpan("manual")
                manual.use { delay(1.milliseconds); check(activeSpan() == manual) }
                manual.end()
                check(!outer.context?.traceId.isNullOrEmpty())
            }
            Response.text("ok")
        }
        get("/alarm") {
            val counter = env.durableObject("COUNTER").getByName("alarm").rpc<CounterRpc>()
            Response.text(counter.alarmResult().await().toString())
        }
        // Only works when deployed.
        get("/workers-ai") {
            val ai = env.ai("WORKERS_AI")
            val embedding = ai.run<_, Embedding>("@cf/baai/bge-small-en-v1.5", mapOf("text" to listOf("Hello")))
            expect(listOf(1, 384), embedding.shape)
            expect(384, embedding.data.single().size)
            val answer = ai.runStream("@cf/meta/llama-3.1-8b-instruct-fp8-fast", Prompt("Say hello", stream = true)).text()
            check(answer.startsWith("data: ")) { answer }
            Response.text("ok")
        }
        get("/slow") { delay(10.seconds); Response.text("too late") }
        get("/fails") { error("secret details") }
        any("/any") { Response.text(request.method) }
        put("/any") { Response.text("put wins") }
        get("/files/*path") { Response.text(param("path")) }
    }

    scheduled { event, env, _ -> env.kv("KV").put("cron", "${event.cron} ${event.scheduledTime.epochSeconds > 0}") }

    queue<Item> { batch, env, _ ->
        for (message in batch.messages) {
            if (message.body.name == "retried" && message.attempts == 1) message.retry() else message.ack()
            env.kv("KV").put("queue-${message.body.name}-${message.attempts}", Body.json(message.body))
        }
    }

    email { message, env, _ ->
        when (message.to.substringBefore("@")) {
            "reject" -> message.reject("No thanks")
            "forward" -> message.forward("other@example.com", headersOf("x-a" to "1"))
            "reply" -> message.reply(EmailAddress(message.to, "Bot"), "Re: Hello", text = "Thank you")
            "reply-mime" -> {
                val headers = listOf(
                    "From: ${message.to}", "To: ${message.from}", "Subject: Re: Hello",
                    "Message-ID: <2@example.com>", "In-Reply-To: ${message.headers.get("message-id")}",
                )
                message.replyMime(message.to, (headers + listOf("", "Raw", "")).joinToString("\r\n"))
            }
        }
        val text = message.bytes().decodeToString()
        env.kv("KV").put("email", "${message.from} ${message.to} ${message.headers.get("subject")} ${"Hi there" in text}")
    }

    connect { socket, _, _ ->
        if (socket.opened().localAddress?.endsWith(":$NODE_PORT") == true) {
            nodeServer
            return@connect socket.handleAsNodeConnection()
        }
        while (true) socket.write("tcp " + (socket.read() ?: break).decodeToString())
    }

    connectUdp { socket, _, _ ->
        while (true) socket.send("udp ".encodeToByteArray() + (socket.receive() ?: break))
    }
}

private const val NODE_PORT = 8793

private val nodeServer by lazy {
    createServer { socket -> socket.on("data") { data: dynamic -> socket.write("node $data") } }.listen(NODE_PORT)
}

private val cors = Cors(listOf("https://a.example", "https://b.example"), credentials = true, maxAge = 60.seconds)

@Serializable
data class Filter(val author: String, val limit: Int = 10, val archived: Boolean = false, val tag: List<String> = emptyList())

@JsExport
class Counter(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    private var ready = false

    init {
        ctx.initialize {
            delay(20.milliseconds)
            ctx.storage.sql.exec("CREATE TABLE IF NOT EXISTS rows (id INTEGER PRIMARY KEY, name TEXT, done INTEGER, data BLOB)")
            ready = true
        }
    }

    override suspend fun fetch(request: Request): Response {
        check(ready) { "An event got in before initialize() finished" }
        durableObjectTests.getValue(request.path.drop(1))(ctx)
        return Response.text("ok")
    }

    override suspend fun alarm(info: AlarmInfo) { ctx.storage.put("alarm", "retries=${info.retryCount}") }

    // RPC
    fun increment(by: Int): Int {
        val value = (ctx.storage.sql.exec("SELECT count(*) AS n FROM rows").one<Map<String, Int>>()).getValue("n")
        return value + by
    }
    suspend fun alarmResult(): String? = ctx.storage.get("alarm")
}

/** Hibernatable WebSockets. */
@JsExport
class Chat(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    init { ctx.webSocketAutoResponse = WebSocketAutoResponse("ping", "pong") }

    override suspend fun fetch(request: Request): Response {
        val (client, server) = WebSocketPair()
        ctx.acceptWebSocket(server, "all", request.query("name")!!)
        server.serializeAttachment(Item(request.query("name")!!))
        return Response.webSocket(client)
    }

    override suspend fun webSocketMessage(socket: WebSocket, message: WebSocketMessage) {
        val sender = socket.deserializeAttachment<Item>()!!
        check(ctx.tags(socket) == listOf("all", sender.name))
        check(ctx.webSockets(sender.name) == listOf(socket))
        check(ctx.webSocketAutoResponse == WebSocketAutoResponse("ping", "pong"))
        val text = when (message) {
            is WebSocketMessage.Text -> message.text
            is WebSocketMessage.Binary -> "${message.bytes.size} bytes"
        }
        for (each in ctx.webSockets("all")) each.send("${sender.name}: $text")
    }

    override suspend fun webSocketClose(socket: WebSocket, event: WebSocketClose) {
        env.kv("KV").put("chat-closed", "${event.code}")
    }
}

@JsExport
class Calculator(ctx: Context, env: Env) : WorkerEntrypoint(ctx, env) {
    fun add(a: Int, b: Int): Int = a + b
    suspend fun slowAdd(a: Int, b: Int): Int = workerScope { delay(5.milliseconds); a + b }
    fun fail(): Int = error("on purpose")
    override suspend fun connect(socket: Socket) = socket.write("got " + socket.read()!!.decodeToString())
    override suspend fun fetch(request: Request) = Response.text("${request.method} ${request.path} ${request.text()}")
}

external interface CalculatorRpc {
    fun add(a: Int, b: Int): Promise<Int>
    fun slowAdd(a: Int, b: Int): Promise<Int>
    fun fail(): Promise<Int>
}

external interface CounterRpc {
    fun increment(by: Int): Promise<Int>
    fun alarmResult(): Promise<String?>
}

@JsExport
class FakeAi(ctx: Context, env: Env) : WorkerEntrypoint(ctx, env) {
    fun run(model: String, input: dynamic): dynamic =
        if (model == "image") flow { emit(byteArrayOf(1, 2, 3)) }.asReadableStream()
        else js("({ response: model + ' ' + input.prompt })")
}

@JsExport
class FakeDispatchNamespace(ctx: Context, env: Env) : WorkerEntrypoint(ctx, env) {
    fun get(name: String): dynamic = env.binding("CALCULATOR")
}

suspend fun <T> timesOut(block: suspend () -> T): Boolean = try {
    withTimeout(100.milliseconds) { block() }
    false
} catch (_: TimeoutCancellationException) {
    true
}
