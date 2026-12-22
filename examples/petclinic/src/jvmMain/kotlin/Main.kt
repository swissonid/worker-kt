import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticResources
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import org.koin.dsl.module

/** PetClinic as a server on the JVM, with SQLite in memory. */
fun main() {
    embeddedServer(Netty, port = System.getenv("PORT")?.toInt() ?: 8080) {
        petClinic(module { single<Database> { Sqlite() } })
        // Cloudflare serves these files without running the Worker.
        routing { staticResources("/", "public") }
    }.start(wait = true)
}
