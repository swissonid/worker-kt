import dev.gwunderlabs.workerkt.D1Exception
import dev.gwunderlabs.workerkt.d1
import dev.gwunderlabs.workerkt.ktor.env
import dev.gwunderlabs.workerkt.ktor.ktor
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.header
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin

/** [Spring PetClinic](https://github.com/spring-projects/spring-petclinic) with Ktor, Koin and D1. */
@JsExport.Default
fun app() = ktor {
    install(Koin) {
        modules(
            module {
                single { env.d1("DB") }
                singleOf(::OwnerRepository)
                singleOf(::VetRepository)
            },
        )
    }
    install(ContentNegotiation) { json() }
    install(StatusPages) {
        exception<NotFoundException> { call, _ ->
            call.respondHtml(HttpStatusCode.NotFound) { errorPage("The requested page was not found.") }
        }
        status(HttpStatusCode.NotFound) { call, status ->
            call.respondHtml(status) { errorPage("The requested page was not found.") }
        }
        exception<Throwable> { call, cause ->
            println("${call.request.local.uri} failed: ${cause.stackTraceToString()}")
            // One database only handles so many queries at a time, and refuses the rest.
            if (cause is D1Exception && "overloaded" in cause.message.orEmpty()) {
                call.response.header(HttpHeaders.RetryAfter, "5")
                call.respondHtml(HttpStatusCode.ServiceUnavailable) { errorPage("Too many visitors. Please try again.") }
            } else {
                call.respondHtml(HttpStatusCode.InternalServerError) { errorPage("An internal server error occurred.") }
            }
        }
    }

    routing {
        get("/") { call.respondHtml { welcomePage() } }
        get("/oups") { error("Expected: this page shows what happens when an exception is thrown") }
        vetRoutes()
        ownerRoutes()
    }
}
