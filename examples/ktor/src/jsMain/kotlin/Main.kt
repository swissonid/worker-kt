import dev.gwunderlabs.workerkt.d1
import dev.gwunderlabs.workerkt.ktor.env
import dev.gwunderlabs.workerkt.ktor.ktor
import dev.gwunderlabs.workerkt.variable
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.authentication
import io.ktor.server.auth.basic
import io.ktor.server.auth.principal
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeStringUtf8
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

@Serializable
data class Greeting(val name: String, val text: String = "Hello")

@JsExport.Default
fun app() = ktor {
    val adminPassword = env.variable("ADMIN_PASSWORD")

    install(ContentNegotiation) { json() }
    install(WebSockets)
    install(StatusPages) {
        exception<IllegalArgumentException> { call, cause ->
            call.respondText(cause.message.orEmpty(), status = HttpStatusCode.BadRequest)
        }
    }
    authentication {
        basic("admin") {
            validate { (name, password) -> UserIdPrincipal(name).takeIf { password == adminPassword } }
        }
    }

    routing {
        get("/") { call.respondText("Hello from Ktor") }

        post("/greetings") {
            val greeting = call.receive<Greeting>()
            require(greeting.name.isNotBlank()) { "A name is required" }
            call.respond(HttpStatusCode.Created, greeting)
        }

        authenticate("admin") {
            get("/admin") { call.respondText("Hello, ${call.principal<UserIdPrincipal>()?.name}") }
        }

        // Streams what several queries return, as they do.
        get("/numbers/{from}") {
            val from = call.parameters["from"]!!.toInt()
            call.respondBytesWriter(ContentType.Text.Plain) {
                for (i in from until from + 5) {
                    writeStringUtf8("${call.env.d1("DB").prepare("SELECT ? AS n", i).first<Int>("n")}\n")
                    flush()
                    delay(20.milliseconds)
                }
            }
        }

        // Counts the bytes of an upload without holding it in memory.
        post("/size") {
            val body = call.receiveChannel()
            val buffer = ByteArray(16 * 1024)
            var size = 0
            while (true) {
                val count = body.readAvailable(buffer)
                if (count == -1) break
                size += count
            }
            call.respondText("$size")
        }

        webSocket("/echo") {
            for (frame in incoming) {
                when (frame) {
                    is Frame.Text -> {
                        val text = frame.readText()
                        if (text == "bye") close(CloseReason(4000, "See you")) else send(Frame.Text("You said: $text"))
                    }
                    else -> send(Frame.Binary(true, frame.data.reversedArray()))
                }
            }
            println("closed with ${closeReason.await()?.code}")
        }
    }
}
