import dev.gwunderlabs.workerkt.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.Serializable

fun <T> expect(expected: T, actual: T) = check(expected == actual) { "Expected <$expected>, but was <$actual>" }

suspend fun expectFailure(message: String, block: suspend () -> Unit) {
    val error = try { block(); null } catch (e: Throwable) { e }
    check(error != null) { "Expected a failure with '$message'" }
    check(message in error.message.orEmpty()) { "Expected '$message' in '${error.message}'" }
}

private val bytes = byteArrayOf(0, 1, 127, -128, -1)

@Serializable
data class ObjectVariable(val foo: Int, val bar: String)

@Serializable
class Row(val id: Long, val name: String?, val done: Boolean, val data: ByteArray)

val tests: Map<String, suspend RouteContext.() -> Unit> by lazy { buildMap {
    put("env") {
        expect("some value", env.variable("TEXT"))
        expect(ObjectVariable(42, "string"), env.objectVariable("OBJECT"))
        check(env.versionMetadata("VERSION").id.isNotEmpty())
        expectFailure("'MISSING' is not configured") { env.kv("MISSING") }
    }
    put("http") {
        val request = Request("https://example.com/a?b=c", "POST", headersOf("x-a" to "1", "x-a" to "2"), Body.json(Item("n")))
        expect("application/json", request.headers.get("content-type"))
        expect("1, 2", request.headers.get("x-a"))
        expect("c", request.query("b"))
        expect(Item("n"), request.clone().json())
        val copy = request.copy(url = "https://example.org/")
        expect("example.org", copy.url.host)
        expect("POST", copy.method)
        expect(Item("n"), copy.json())
        expectFailure("Invalid JSON body") { Request("https://a.b", "POST", body = Body.text("{")).json<Item>() }

        val response = Response.json(Item("n"), 201).withHeader("x-a", "1").withCookie("a=1").withCookie("b=2")
        expect(listOf("a=1", "b=2"), response.headers.getSetCookie().toList())
        expect("""{"name":"n","count":1,"note":null}""", response.clone().text())
        expect(418, response.withStatus(418).status)
        expect(Item("n"), response.json())
        expect(true, response.bodyUsed)
        expect(bytes.toList(), Response.bytes(bytes).bytes().toList())
        expect("https://a.b/", Response.redirect("https://a.b/", 307).headers.get("location"))
        expect(null, Response.empty().body)
        expect(Item("cf"), Response(cf = jsonOf(Item("cf"))).cf())

        val form = FormData()
        form["text"] = "a"
        form.append("text", "b")
        form["file"] = File(bytes, "f.bin", "x/y")
        val sent = Response(Body.form(form)).formData()
        expect(2, sent.getAll("text").size)
        expect(bytes.toList(), sent.file("file")!!.bytes().toList())
        expect("x/y", sent.file("file")!!.type)
        expect(null, sent.field("file"))
    }
    put("streams") {
        val stream = flowOf("a", "b").toBytes().asReadableStream()
        expect(listOf("a", "b"), stream.asFlow().toList().map { it.decodeToString() })
        expect("ab", flowOf("a", "b").toBytes().asReadableStream(2).text())
        expectFailure("") { flowOf("a", "b").toBytes().asReadableStream(3).text() }
        val (left, right) = flowOf("a").toBytes().asReadableStream().tee()
        expect("aa", left.text() + right.text())
        expectFailure("boom") { kotlinx.coroutines.flow.flow<ByteArray> { error("boom") }.asReadableStream().text() }
        val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        expect(sha, flowOf("a", "bc").toBytes().digest(DigestAlgorithm.SHA256).toHexString())
        expect(sha, flowOf("abc").toBytes().asReadableStream().digest(DigestAlgorithm.SHA256).toHexString())
    }
    put("timeout") {
        check(timesOut { env.service("SELF").fetch("https://self/slow") })
        val controller = AbortController().apply { abort() }
        expectFailure("abort") { fetch("https://example.com", signal = controller.signal) }
    }
    put("kv") {
        val kv = env.kv("KV")
        kv.put("text", "value", expirationTtl = 1.hours, metadata = jsonOf(Item("meta")))
        kv.put("json", Body.json(Item("json")), expiration = Clock.System.now() + 1.days)
        kv.put("bytes", Body.bytes(bytes))
        kv.put("stream", Body.stream(flowOf("st", "ream").toBytes()))
        expect("value", kv.get("text", cacheTtl = 1.minutes))
        expect(null, kv.get("missing"))
        expect(Item("json"), kv.getJson("json"))
        expect(bytes.toList(), kv.getBytes("bytes")!!.toList())
        expect("stream", kv.getStream("stream")!!.text())
        expect(null, kv.getBytes("missing"))
        val entry = kv.getWithMetadata("text")
        expect("value", entry.value)
        expect(Item("meta"), entry.metadata())
        expect(null, kv.getWithMetadata("missing").value)
        expect(Item("json"), kv.getJsonWithMetadata<Item>("json").value)
        expect(5, kv.getBytesWithMetadata("bytes").value!!.size)
        expect("stream", kv.getStreamWithMetadata("stream").value!!.text())
        expect(mapOf("text" to "value", "missing" to null), kv.getAll(listOf("text", "missing")))
        expect(emptyMap(), kv.getAll(emptyList()))
        expect(Item("json"), kv.getAllJson<Item>(listOf("json"))["json"])
        expect(Item("meta"), kv.getAllWithMetadata(listOf("text", "missing"))["text"]!!.metadata())
        expect(Item("json"), kv.getAllJsonWithMetadata<Item>(listOf("json"))["json"]!!.value)

        for (i in 1..3) kv.put("list-$i", "x", metadata = jsonOf(i))
        val page = kv.list(prefix = "list-", limit = 2)
        expect(listOf(1, 2), page.keys.map { it.metadata<Int>() })
        expect(listOf("list-3"), kv.list(prefix = "list-", cursor = page.cursor).keys.map { it.name })
        expect(null, kv.list(prefix = "list-").cursor)
        check(kv.list(prefix = "text").keys.single().expiration!! > Clock.System.now())
        kv.delete("text")
        expect(null, kv.get("text"))
    }
    put("d1") {
        val db = env.d1("DB")
        db.exec("DROP TABLE IF EXISTS rows")
        db.exec("CREATE TABLE rows (id INTEGER PRIMARY KEY, name TEXT, done INTEGER NOT NULL, data BLOB)")
        val insert = db.prepare("INSERT INTO rows (id, name, done, data) VALUES (?, ?, ?, ?) RETURNING *")
        val results = db.batch(insert.bind(9007199254740991L, null, true, bytes), insert.bind(2, "b", false, bytes))
        expect(1, results[0].meta.changes)
        val row = results[0].results<Row>().single()
        expect(listOf(9007199254740991L, null, true, bytes.toList()), listOf(row.id, row.name, row.done, row.data.toList()))
        expect("b", db.prepare("SELECT * FROM rows WHERE id = ?", 2).first<Row>()!!.name)
        expect(null, db.prepare("SELECT * FROM rows WHERE id = ?", 3).first<Row>())
        expect("b", db.prepare("SELECT * FROM rows WHERE id = 2").first<String>("name"))
        expect(null, db.prepare("SELECT * FROM rows WHERE name IS NULL").first<String>("name"))
        expect(listOf(listOf<Any?>(2, "b")), db.prepare("SELECT id, name FROM rows WHERE id = 2").raw())
        val (names, rows) = db.prepare("SELECT id, name FROM rows").rawWithColumnNames()
        expect(listOf("id", "name"), names)
        expect(2, rows.size)
        expectFailure("no such table") { db.prepare("SELECT * FROM nope").run() }
        expectFailure("limited to 53 bits") { db.prepare("SELECT ?", Long.MAX_VALUE) }

        val session = db.session(D1Session.FIRST_PRIMARY)
        expect(2, session.prepare("SELECT count(*) AS n FROM rows").first<Int>("n"))
        val resumed = db.session(session.bookmark)
        expect(1, resumed.batch(resumed.prepare("SELECT 1 AS one")).size)
    }
    put("r2") {
        val bucket = env.r2("BUCKET")
        val metadata = R2HttpMetadata(contentType = "text/plain", cacheExpiry = Clock.System.now() + 1.days)
        val sha = R2Checksum.sha256(flowOf("content").toBytes().digest(DigestAlgorithm.SHA256))
        val stored = bucket.put("a/1", Body.text("content"), metadata, mapOf("k" to "v"), sha)!!
        expect(7L, stored.size)
        expect("content", bucket.get("a/1")!!.text())
        expect(null, bucket.get("missing"))
        val head = bucket.head("a/1")!!
        expect(null, head.body)
        expect("text/plain", head.httpMetadata.contentType)
        check(head.httpMetadata.cacheExpiry != null && head.uploaded <= Clock.System.now() + 1.minutes)
        expect(mapOf("k" to "v"), head.customMetadata)
        check(head.sha256 != null && head.md5 != null && head.sha1 == null)
        expect("\"${head.etag}\"", head.httpEtag)
        val headers = Headers().also(head::writeHttpMetadata)
        expect("text/plain", headers.get("content-type"))
        expectFailure("without its body") { head.text() }

        expect("nte", bucket.get("a/1", range = R2Range.Slice(2, 3))!!.text())
        expect("ntent", bucket.get("a/1", range = R2Range.Slice(2))!!.text())
        val suffix = bucket.get("a/1", range = R2Range.Suffix(2))!!
        expect(R2Range.Slice(5, 2), suffix.range)
        expect("nt", suffix.text())
        expect(null, bucket.get("a/1", onlyIf = R2Conditional(etagDoesNotMatch = head.etag))!!.body)
        expect(null, bucket.put("a/1", Body.text("x"), onlyIf = R2Conditional(etagMatches = "nope")))
        expectFailure("") { bucket.put("bad", Body.text("x"), checksum = sha) }

        bucket.put("a/2", Body.stream(flowOf("st", "ream").toBytes().asReadableStream(6)))
        bucket.put("b", Body.bytes(bytes))
        expect(bytes.toList(), bucket.get("b")!!.bytes().toList())
        val page = bucket.list(limit = 1, include = setOf(R2Include.CUSTOM_METADATA))
        expect("v", page.objects.single().customMetadata["k"])
        expect(listOf("a/2", "b"), bucket.list(cursor = page.cursor).objects.map { it.key })
        expect(listOf("a/"), bucket.list(delimiter = "/").delimitedPrefixes)

        val upload = bucket.createMultipartUpload("multi", metadata)
        val first = upload.uploadPart(1, Body.bytes(ByteArray(5 * 1024 * 1024)))
        val second = bucket.resumeMultipartUpload("multi", upload.uploadId).uploadPart(2, Body.text("end"))
        expect(5L * 1024 * 1024 + 3, upload.complete(listOf(first, second)).size)
        bucket.createMultipartUpload("aborted").abort()
        bucket.delete("multi")
        bucket.delete(listOf("a/1", "a/2", "b"))
        expect(emptyList(), bucket.list().objects.map { it.key })
    }
    put("cache") {
        for (cache in listOf(Cache.default, Cache.named("other"))) {
            val url = "https://example.com/cached"
            expect(null, cache.get(url))
            cache.put(url, Response.text("cached").withHeader("cache-control", "max-age=60"))
            val hit = cache.get(Request(url))!!
            // The headers of cached responses are immutable, so this has to copy.
            expect("cached", hit.withHeader("x-a", "1").also { expect("1", it.headers.get("x-a")) }.text())
            expect(true, cache.delete(url))
            expect(false, cache.delete(Request(url)))
        }
    }
    put("fetcher") {
        val calculator = env.service("CALCULATOR")
        expect("PUT /x body", calculator.fetch("https://any/x", "PUT", body = Body.text("body")).text())
        expect("POST /y body", calculator.fetch(Request("https://any/y", "POST", body = Body.text("body"))).text())
        expect("Hello from a static asset", env.assets("ASSETS").fetch("https://any/hello.txt").text().trim())
        expect("GET /z ", env.dispatchNamespace("DISPATCH").get("customer").fetch("https://any/z").text())
    }
    put("rpc") {
        val calculator = env.service("CALCULATOR").rpc<CalculatorRpc>()
        expect(3, calculator.add(1, 2).await())
        expect(5, calculator.slowAdd(2, 3).await())
        expectFailure("on purpose") { calculator.fail().await() }
        val counter = env.durableObject("COUNTER").getByName("rpc").rpc<CounterRpc>()
        expect(5, counter.increment(5).await())
    }
    put("tcp-to-service") {
        val socket = env.service("CALCULATOR").connect("any", 1234)
        socket.write("hi")
        expect("got hi", socket.read()!!.decodeToString())
        socket.close()
    }
    put("durable-object-ids") {
        val counters = env.durableObject("COUNTER")
        val id = counters.idFromName("a")
        expect(id, counters.idFromString(id.toString()))
        expect("a", id.name)
        check(counters.newUniqueId() != counters.newUniqueId())
        expect(id, counters.getByName("a", locationHint = "weur").id)
    }
    put("analytics-engine") {
        env.analyticsEngine("ANALYTICS").writeDataPoint("index", listOf("text", bytes), listOf(1.0, 2.5))
    }
    put("rate-limiter") {
        val limiter = env.rateLimiter("LIMITER")
        expect(listOf(true, true, false), List(3) { limiter.limit("me") })
    }
    put("secrets-store") { expect("stored", env.secretsStore("STORED_SECRET").get()) }
    put("hyperdrive") {
        val hyperdrive = env.hyperdrive("HYPERDRIVE")
        expect(listOf("user", "pass", "shop"), listOf(hyperdrive.user, hyperdrive.password, hyperdrive.database))
        check(hyperdrive.connectionString.startsWith("postgres") && hyperdrive.port > 0)
    }
    put("queue-metrics") { check(env.queue("QUEUE").metrics().backlogCount >= 0) }
    put("ai") {
        expect("llm hello", env.ai("AI").run<_, Map<String, String>>("llm", mapOf("prompt" to "hello"))["response"])
        expect(3, env.ai("AI").runStream("image", mapOf("prompt" to "cat")).bytes().size)
        expectFailure("Use run() instead") { env.ai("AI").runStream("llm", mapOf("prompt" to "x")) }
    }
    put("email") {
        val email = env.sendEmail("EMAIL")
        val message = Email("a@example.com", "b@example.com", "Subject", text = "Text", html = "<b>Html</b>")
        email.send(message.copy(attachments = listOf(EmailAttachment("a.bin", "x/y", bytes)), cc = listOf(EmailAddress("c@example.com", "C"))))
        val mime = "From: a@example.com\r\nTo: b@example.com\r\nMessage-ID: <1@example.com>\r\nSubject: Hi\r\n\r\nHi\r\n"
        email.sendMime("a@example.com", "b@example.com", mime)
    }
    put("cf") {
        val cf = request.cf
        if (cf != null) check(cf.colo != null && cf.httpProtocol != null)
        val properties = CfProperties(cacheTtl = 1, image = ImageOptions(width = 1, gravity = ImageOptions.Gravity.at(0.5, 1.0)))
        Request("https://example.com", cf = properties)
    }
    for (name in durableObjectTests.keys) put("durable-object-$name") {
        val response = env.durableObject("COUNTER").getByName(name).fetch("https://object/$name")
        expect("ok", response.text())
    }
} }

private fun kotlinx.coroutines.flow.Flow<String>.toBytes() =
    kotlinx.coroutines.flow.flow { collect { emit(it.encodeToByteArray()) } }

/** Run inside of the `Counter` object. */
val durableObjectTests: Map<String, suspend (DurableObjectState) -> Unit> = buildMap {
    put("storage") { ctx ->
        val storage = ctx.storage
        expect(null, storage.get<Item>("a"))
        storage.put("a", Item("a"))
        storage.putAll(mapOf("b" to Item("b"), "c" to Item("c")))
        expect(Item("a"), storage.get<Item>("a", allowConcurrency = true, noCache = true))
        expect(setOf("a", "b"), storage.getAll<Item>(listOf("a", "b", "missing")).keys)
        expect(listOf("c", "b", "a"), storage.list<Item>(reverse = true).keys.toList())
        expect(listOf("b"), storage.list<Item>(startAfter = "a", limit = 1).keys.toList())
        expect(listOf("b"), storage.list<Item>(start = "b", end = "c").keys.toList())
        expect(true, storage.delete("a"))
        expect(1, storage.delete(listOf("b", "missing")))
        storage.putRaw("date", js("new Date(5)"))
        expect(5.0, storage.getRaw("date").getTime().unsafeCast<Double>())
        storage.sync()
        storage.deleteAll()
        expect(emptyMap(), storage.list<Item>())
    }
    put("transactions") { ctx ->
        val storage = ctx.storage
        expect(7, storage.transaction { it.put("n", 1); it.get<Int>("n")!! + 6 })
        expectFailure("undo") { storage.transaction { it.put("n", 2); error("undo") } }
        storage.transaction { it.put("n", 3); it.rollback() }
        expect(1, storage.get<Int>("n"))
        val sql = storage.sql
        expectFailure("undo") {
            storage.transactionSync { sql.exec("INSERT INTO rows (id, done) VALUES (1, 0)"); error("undo") }
        }
        expect(0, sql.exec("SELECT * FROM rows").rawSequence().count())
    }
    put("sql") { ctx ->
        val sql = ctx.storage.sql
        sql.exec("DELETE FROM rows")
        val insert = "INSERT INTO rows (id, name, done, data) VALUES (?, ?, ?, ?)"
        expect(1, sql.exec(insert, 1L, "a", true, bytes).rowsWritten)
        sql.exec(insert, 2, null, false, byteArrayOf())
        val cursor = sql.exec("SELECT * FROM rows ORDER BY id")
        expect(listOf("id", "name", "done", "data"), cursor.columnNames)
        val (first, second) = cursor.toList<Row>()
        expect(listOf(1L, "a", true, bytes.toList()), listOf(first.id, first.name, first.done, first.data.toList()))
        expect(listOf(null, false, 0), listOf(second.name, second.done, second.data.size))
        expect(2, cursor.rowsRead)
        expect("a", sql.exec("SELECT * FROM rows WHERE id = 1").one<Row>().name)
        expectFailure("") { sql.exec("SELECT * FROM rows").one<Row>() }
        expect(listOf<Any?>(1, "a"), sql.exec("SELECT id, name FROM rows ORDER BY id").rawSequence().first())
        check(sql.databaseSize > 0)
        expectFailure("syntax error") { sql.exec("SELEC") }
    }
    put("concurrency") { ctx ->
        expect("done", ctx.blockConcurrencyWhile { delay(5.milliseconds); "done" })
        ctx.waitUntil { ctx.storage.put("waited", true) }
        expect(null, ctx.container)
        check(ctx.id.toString().length == 64)
    }
    put("alarm") { ctx ->
        expect(null, ctx.storage.getAlarm())
        ctx.storage.setAlarm(1.hours)
        check(ctx.storage.getAlarm()!! > Clock.System.now())
        ctx.storage.deleteAlarm()
        expect(null, ctx.storage.getAlarm())
        ctx.storage.setAlarm(Clock.System.now() + 50.milliseconds)
    }
}
