// Ported to Kotlin from the test Worker of https://github.com/cloudflare/workers-rs, licensed under Apache-2.0.

import dev.gwunderlabs.workerkt.*
import kotlin.js.Date
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

@Serializable
private data class Person(val id: Int, val name: String, val age: Int)

@Serializable
private data class NullablePerson(val id: Int, val name: String?, val age: Int?)

private const val BY_ID = "SELECT * FROM people WHERE id = ?"

fun Router.d1Routes() {
    fun test(name: String, block: suspend (D1Database) -> Unit) = get("/d1/$name") {
        block(env.d1("DB"))
        Response.text("ok")
    }
    post("/d1/exec") { Response.text("${env.d1("DB").exec(request.text()).count}") }
    test("prepared") { db ->
        val unbound = db.prepare("SELECT * FROM people WHERE name = ?")
        val ryan = unbound.bind("Ryan Upton")
        expect(listOf(Person(6, "Ryan Upton", 21)), ryan.all<Person>())
        expect(Person(6, "Ryan Upton", 21), ryan.first<Person>())
        expect("Ryan Upton", ryan.first<String>("name"))
        expect(listOf(listOf<Any?>(6, "Ryan Upton", 21)), ryan.raw())
        val columns = listOf("id", "name", "age")
        expect(columns to listOf(listOf<Any?>(6, "Ryan Upton", 21)), ryan.rawWithColumnNames())
        expect(columns to emptyList(), unbound.bind("Nobody At All").rawWithColumnNames())
        expect(92, unbound.bind("John Smith").first<Person>()?.age)
        expect(19, unbound.bind("Dorian Fischer").first<Person>()?.age)
    }
    test("batch") { db ->
        val results = db.batch(
            db.prepare("SELECT * FROM people WHERE id < 4"), db.prepare("SELECT * FROM people WHERE id > 4"),
        )
        expect(listOf(listOf(1, 2, 3), listOf(5, 6)), results.map { result -> result.results<Person>().map { it.id } })
    }
    test("session_prepare_and_batch") { db ->
        val session = db.session()
        expect(null, session.bookmark)
        expect(Person(6, "Ryan Upton", 21), session.prepare(BY_ID, 6).first<Person>())
        val primary = db.session(D1Session.FIRST_PRIMARY)
        val results = primary.batch(
            primary.prepare("SELECT * FROM people WHERE id < 3"), primary.prepare("SELECT * FROM people WHERE id > 5"),
        )
        expect(listOf(listOf(1, 2), listOf(6)), results.map { result -> result.results<Person>().map { it.id } })
    }
    test("session_bookmark_roundtrip") { db ->
        val session = db.session(D1Session.FIRST_UNCONSTRAINED)
        expect(1, session.prepare(BY_ID, 1).first<Person>()?.id)
        val resumed = db.session(session.bookmark ?: D1Session.FIRST_PRIMARY)
        expect("John Smith", resumed.prepare(BY_ID, 4).first<Person>()?.name)
    }
    test("error") { db ->
        val error = runCatching { db.exec("THIS IS NOT VALID SQL") }.exceptionOrNull() as D1Exception
        val expected = "Error in line 1: THIS IS NOT VALID SQL: near \"THIS\": syntax error at offset 0: SQLITE_ERROR"
        check(expected in error.message!!) { error.message!! }
    }
    test("jsvalue_null_is_null") { expect(JsonNull, jsonOf<String?>(null)) }
    test("serialize_optional_none") { expect(JsonNull, jsonOf<String?>(null)) }
    test("serialize_optional_some") { expect(JsonPrimitive("Hello"), jsonOf<String?>("Hello")) }
    test("deserialize_optional_none") {
        val json = """{"id":1,"name":null,"age":null}"""
        expect(NullablePerson(1, null, null), WorkerJson.decodeFromString(json))
    }
    val insert = "INSERT INTO nullable_people (id, name, age) VALUES (?1, ?2, ?3)"
    suspend fun D1Database.nullable(id: Int) =
        prepare("SELECT * FROM nullable_people WHERE id = ?", id).first<NullablePerson>()
    test("insert_and_retrieve_optional_none") { db ->
        db.prepare(insert, 3, null, null).run()
        expect(NullablePerson(3, null, null), db.nullable(3))
    }
    test("insert_and_retrieve_optional_some") { db ->
        db.prepare(insert, 4, "Dude", 12).run()
        expect(NullablePerson(4, "Dude", 12), db.nullable(4))
    }
    test("retrieve_optional_none") { expect(NullablePerson(1, null, null), it.nullable(1)) }
    test("retrieve_optional_some") { expect(NullablePerson(2, "Wynne Ogley", 67), it.nullable(2)) }
    test("retrive_first_none") { expect(null, it.nullable(9999)) }
    test("deserialize_with_type_mismatch") { db ->
        val result = db.prepare("SELECT 'hello' AS id, NULL AS name, NULL AS age").run()
        val error = runCatching { result.results<NullablePerson>() }.exceptionOrNull()
        check("invalid type" in error?.message.orEmpty()) { "Did not get the right error: $error" }
    }
}

@Serializable
private data class Metadata(val a: String = "", val b: Int = 0)

@Serializable
private data class MapValue(val id: String, val map: Map<String, String>, val value: JsonElement)

fun Router.kvRoutes() {
    post("/kv/:key/:value") {
        val kv = env.kv("SOME_NAMESPACE")
        kv.put(param("key"), param("value"))
        Response.json(Keys(kv.list().keys.map { Key(it.name) }))
    }
    fun test(name: String, block: suspend (KvNamespace) -> Unit) = get("/kv/$name") {
        block(env.kv("TEST"))
        Response.text("passed")
    }
    get("/kv/get") { Response.text(env.kv("TEST").get("simple") ?: throw HttpException(404, "not found")) }
    test("get-not-found") { expect(null, it.get("not_found")) }
    test("list-keys") { expect(1, it.list().keys.size) }
    test("put-simple") {
        it.put("put_a", "test")
        expect("test", it.get("put_a"))
    }
    test("put-metadata") {
        it.put("put_b", "test", metadata = jsonOf(100))
        val entry = it.getWithMetadata("put_b")
        expect("test" to 100, entry.value to entry.metadata<Int>())
    }
    test("put-metadata-struct") {
        it.put("put_d", "test", metadata = jsonOf(Metadata()))
        val entry = it.getWithMetadata("put_d")
        expect("test" to Metadata(), entry.value to entry.metadata<Metadata>())
    }
    test("put-expiration") {
        val expiration = Instant.fromEpochSeconds(2_000_000_000)
        it.put("put_c", "test", expiration = expiration)
        expect("test", it.get("put_c"))
        expect(expiration, it.list(prefix = "put_c").keys.single().expiration)
    }
    post("/kv/put-struct-map") {
        val input = request.json<MapValue>()
        env.kv("TEST").put("put_struct_map", Body.json(input))
        checkSame(input, env.kv("TEST").getJson("put_struct_map"))
    }
    test("get-bulk") {
        it.put("bulk_a", "value_a")
        expect(mapOf("bulk_a" to "value_a", "bulk_missing" to null), it.getAll(listOf("bulk_a", "bulk_missing")))
    }
    test("get-bulk-empty") { expect(emptyMap(), it.getAll(emptyList())) }
    test("get-bulk-limit") { kv -> check(runCatching { kv.getAll(List(101) { "key_$it" }) }.isFailure) }
}

private fun <T> checkSame(expected: T, actual: T) = checked("passed") { expect(expected, actual) }

private val httpMetadata = R2HttpMetadata(
    contentType = "text/text",
    contentLanguage = "en-US",
    contentDisposition = "inline",
    contentEncoding = "gzip",
    cacheControl = "immutable",
    cacheExpiry = Instant.fromEpochMilliseconds(1_700_000_000_123),
)
private val customMetadata = mapOf("a" to "b")
private var seeded = false

private suspend fun R2Bucket.putWithProperties(key: String): R2Object {
    val digest = DigestStream(DigestAlgorithm.MD5)
    digest.write("example".encodeToByteArray())
    return put(key, Body.text("example"), httpMetadata, customMetadata, R2Checksum.md5(digest.finish()))!!
}

private suspend fun Env.seededBucket(): R2Bucket {
    val bucket = r2("SEEDED_BUCKET")
    if (!seeded) {
        seeded = true
        bucket.put("no-props", "text")
        bucket.put("no-props-no-body", Body.Empty)
        bucket.putWithProperties("with-props")
    }
    return bucket
}

fun Router.r2Routes() {
    fun test(method: String, name: String, block: suspend (Env) -> Unit) = on(method, "/r2/$name") {
        block(env)
        Response.text("ok")
    }
    test("GET", "list-empty") { env ->
        val list = env.r2("EMPTY_BUCKET").list()
        expect(0, list.objects.size)
        expect(null, list.cursor)
    }
    test("GET", "list") { env ->
        val bucket = env.seededBucket()
        expect(3, bucket.list().objects.size)
        expect(null, bucket.list().cursor)
        val first = bucket.list(limit = 1)
        expect(1, first.objects.size)
        expect(2, bucket.list(cursor = first.cursor!!).objects.size)
        expect(2, bucket.list(prefix = "no-").objects.size)
        val custom = bucket.list(include = setOf(R2Include.CUSTOM_METADATA))
        expect(1, custom.objects.count { it.customMetadata.isNotEmpty() })
        val http = bucket.list(include = setOf(R2Include.HTTP_METADATA))
        expect(1, http.objects.count { it.httpMetadata.contentType != null })
    }
    get("/r2/list-without-include") {
        val item = env.seededBucket().list().objects.single { it.key == "with-props" }
        Response.text("content_type=${rust(item.httpMetadata.contentType)} custom=${item.customMetadata}")
    }
    test("GET", "get-empty") { env ->
        val bucket = env.r2("EMPTY_BUCKET")
        expect(null, bucket.get("doesnt-exist"))
        val now = Clock.System.now()
        expect(null, bucket.get("doesnt-exist-with-properties", R2Conditional("b", "a", now, now)))
    }
    test("GET", "get") { env ->
        val bucket = env.seededBucket()
        expect("text", bucket.get("no-props")!!.text())
        val item = bucket.get("with-props")!!
        expect("example", item.text())
        expect(customMetadata, item.customMetadata)
        expect(httpMetadata, item.httpMetadata)
    }
    test("PUT", "put") { env ->
        val bucket = env.r2("PUT_BUCKET")
        bucket.put("text", "text")
        bucket.put("bytes", Body.bytes(ByteArray(32)))
        bucket.put("empty", Body.Empty)
        val chunks = flow { repeat(16) { emit(ByteArray(16)) } }
        bucket.put("stream", Body.stream(chunks.asReadableStream(16 * 16)))
        expect("text", bucket.get("text")!!.text())
        expect(32, bucket.get("bytes")!!.bytes().size)
        expect(0, bucket.get("empty")!!.bytes().size)
        expect(16 * 16, bucket.get("stream")!!.bytes().size)
    }
    test("PUT", "put-properties") { env ->
        val stored = env.r2("PUT_BUCKET").putWithProperties("with_props")
        expect(customMetadata, stored.customMetadata)
        expect(httpMetadata, stored.httpMetadata)
    }
    test("DELETE", "delete") { env ->
        val bucket = env.r2("DELETE_BUCKET")
        bucket.put("key", Body.Empty)
        expect(1, bucket.list().objects.size)
        bucket.delete("key")
        val keys = List(1000) { "key_$it" }
        for (key in keys) bucket.put(key, Body.Empty)
        expect(1000, bucket.list().objects.size)
        bucket.delete(keys)
        expect(0, bucket.list().objects.size)
    }
    for ((name, range, expected) in listOf(
        Triple("offset-length", R2Range.Slice(2, 3), "234"),
        Triple("suffix", R2Range.Suffix(3), "789"),
        Triple("none", null, "0123456789"),
    )) get("/r2/get-range/$name") {
        val bucket = env.r2("PUT_BUCKET")
        bucket.put("range", "0123456789")
        val item = bucket.get("range", range = range)!!
        expect(expected, item.text())
        val read = item.range as R2Range.Slice
        Response.text("Ok(OffsetWithLength { offset: ${read.offset}, length: ${read.length} })")
    }
}

@Serializable
private data class QueueBody(val id: String, val id_string: String)

@Serializable
private data class MessageMetadata(val message_id: String, val body_id: String, val timestamp: String, val attempts: Int)

@Serializable
private data class Backlog(val backlog_count: Long, val backlog_bytes: Long, val oldest_message_timestamp: Long?)

private val received = mutableListOf<QueueBody>()
private val receivedMaps = mutableListOf<MapValue>()
private val receivedMetadata = mutableListOf<MessageMetadata>()
private val failedOnce = mutableSetOf<String>()

fun consume(batch: MessageBatch<JsonElement>) {
    if (batch.queue == "map_queue") {
        batch.messages.mapTo(receivedMaps) { WorkerJson.decodeFromJsonElement(it.body) }
        return
    }
    val messages = batch.messages.map { it to WorkerJson.decodeFromJsonElement<QueueBody>(it.body) }
    for ((_, body) in messages) {
        if (body.id_string.startsWith("fail-once:") && failedOnce.add(body.id)) error("fail-once message, retry the batch")
    }
    for ((message, body) in messages) {
        received += body
        receivedMetadata += MessageMetadata(message.id, body.id, message.timestamp.toString(), message.attempts)
    }
}

@OptIn(ExperimentalUuidApi::class)
fun Router.queueRoutes() {
    post("/queue/send/:id") {
        val id = Uuid.parse(param("id")).toString()
        env.queue("my_queue").send(QueueBody(id, id))
        Response.text("Message sent")
    }
    post("/queue/send_batch") {
        env.queue("my_queue").sendBatch(request.json<List<QueueBody>>())
        Response.text("Message sent")
    }
    get("/queue") { Response.json(received) }
    get("/queue/metadata") { Response.json(receivedMetadata) }
    post("/queue/metrics") {
        env.queue("metrics_queue").send(QueueBody("1", "1"))
        Response.text("Message sent")
    }
    get("/queue/metrics") {
        val metrics = env.queue("metrics_queue").metrics()
        val oldest = metrics.oldestMessageTimestamp?.toEpochMilliseconds()
        Response.json(Backlog(metrics.backlogCount, metrics.backlogBytes, oldest))
    }
    post("/queue/map/send") {
        env.queue("map_queue").send(request.json<MapValue>())
        Response.text("Message sent")
    }
    post("/queue/map/send_batch") {
        env.queue("map_queue").sendBatch(request.json<List<MapValue>>())
        Response.text("Message sent")
    }
    get("/queue/map") { Response.json(receivedMaps) }
}

@Serializable
private data class SendResult(val ok: Boolean, val messageId: String?, val error: String?)

private const val SENDER = "allowed-sender@example.com"
private const val RECIPIENT = "allowed-recipient@example.com"
private const val BAD_SENDER = "evil@example.com"
private const val BAD_RECIPIENT = "nope@example.com"

private fun mime(from: String = SENDER, to: String = RECIPIENT, withId: Boolean = true) = listOfNotNull(
    "From: $from", "To: $to", "Subject: Integration test", "Date: Thu, 01 Jan 1970 00:00:00 +0000",
    "Message-ID: <${Date.now()}@example.com>".takeIf { withId }, "", "hello from an integration test", "",
).joinToString("\r\n")

private suspend fun EmailSender.sendScenario(name: String): String {
    fun structured(from: String = SENDER, to: String = RECIPIENT) =
        Email(from, to, "structured integration test", text = "hello from the structured path")
    return when (name) {
        "mime-ok" -> sendMime(SENDER, RECIPIENT, mime())
        "mime-stream" -> {
            val bytes = mime().encodeToByteArray()
            sendMime(SENDER, RECIPIENT, flow { emit(bytes) }.asReadableStream(bytes.size.toLong()))
        }
        "mime-missing-message-id" -> sendMime(SENDER, RECIPIENT, mime(withId = false))
        "mime-disallowed-sender" -> sendMime(BAD_SENDER, RECIPIENT, mime(from = BAD_SENDER))
        "mime-disallowed-recipient" -> sendMime(SENDER, BAD_RECIPIENT, mime(to = BAD_RECIPIENT))
        "mime-from-mismatch" -> sendMime(SENDER, RECIPIENT, mime(from = "mismatched@example.com"))
        "structured-ok" -> send(structured())
        "structured-with-name" -> send(
            structured().copy(from = EmailAddress(SENDER, "Integration"), text = null, html = "<p>hello</p>"),
        )
        "structured-disallowed-sender" -> send(structured(from = BAD_SENDER))
        "structured-disallowed-recipient" -> send(structured(to = BAD_RECIPIENT))
        "structured-with-attachment" -> {
            val attachment = EmailAttachment("hello.txt", "text/plain", "hello attachment".encodeToByteArray())
            send(structured().copy(attachments = listOf(attachment)))
        }
        else -> throw HttpException(400, "unknown scenario: $name")
    }
}

fun Router.emailRoutes() {
    get("/send-email") {
        val result = runCatching { env.sendEmail("EMAIL").sendScenario(request.query("scenario")!!) }
        Response.json(SendResult(result.isSuccess, result.getOrNull(), result.exceptionOrNull()?.toString()))
    }
}

@Serializable
private data class Outcome(val success: Boolean, val key: String? = null, val index: Int? = null)

@Serializable
private data class Outcomes(val results: List<Outcome>)

@Serializable
private data class AiInput(val prompt: String, val max_tokens: Int?, val tool: JsonObject)

@OptIn(ExperimentalUuidApi::class)
fun Router.bindingRoutes() {
    get("/rate-limit/check") { Response.json(Outcome(env.rateLimiter("TEST_RATE_LIMITER").limit("test-key"))) }
    get("/rate-limit/key/:key") {
        Response.json(Outcome(env.rateLimiter("TEST_RATE_LIMITER").limit(param("key")), param("key")))
    }
    get("/rate-limit/bulk-test") {
        val limiter = env.rateLimiter("TEST_RATE_LIMITER")
        Response.json(Outcomes(List(15) { "bulk-test-${it % 3}".let { key -> Outcome(limiter.limit(key), key, it) } }))
    }
    get("/rate-limit/reset") {
        val limiter = env.rateLimiter("TEST_RATE_LIMITER")
        val key = "reset-test-${Date.now()}"
        Response.json((1..12).associate { "request_$it" to limiter.limit(key) })
    }
    get("/get-from-secret-store") { Response.text(env.secretsStore("SECRETS").get()) }
    get("/get-from-secret-store-missing") { Response.text(env.secretsStore("MISSING_SECRET").get()) }
    get("/analytics-engine") {
        val dataset = env.analyticsEngine("HTTP_ANALYTICS")
        dataset.writeDataPoint("index1", listOf(request.method, Uuid.random().toByteArray()), listOf(200.0))
        Response.text("Events sent")
    }
    get("/ai/run-input") {
        // The binding only exists remotely, so this one returns what it receives.
        val env = js("({ AI: { run: function (model, input) { return Promise.resolve(JSON.stringify(input)); } } })")
        val parameters = """{"parameters":{"type":"object","properties":{}}}"""
        val input = AiInput("hi", null, WorkerJson.decodeFromString(parameters))
        Response.text(env.unsafeCast<Env>().ai("AI").run<AiInput, String>("@cf/test", input))
    }
}
