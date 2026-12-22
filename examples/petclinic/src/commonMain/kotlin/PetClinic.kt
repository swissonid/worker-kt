import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.header
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import org.koin.core.module.Module
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin

private val repositories = module {
    singleOf(::OwnerRepository)
    singleOf(::VetRepository)
}

/**
 * [Spring PetClinic](https://github.com/spring-projects/spring-petclinic) with Ktor and Koin.
 * [platform] provides the [Database].
 */
fun Application.petClinic(platform: Module) {
    install(Koin) { modules(platform, repositories) }
    install(ContentNegotiation) { json() }
    install(StatusPages) {
        exception<NotFoundException> { call, _ ->
            call.respondHtml(HttpStatusCode.NotFound) { errorPage("The requested page was not found.") }
        }
        status(HttpStatusCode.NotFound) { call, status ->
            call.respondHtml(status) { errorPage("The requested page was not found.") }
        }
        exception<DatabaseBusyException> { call, _ ->
            call.response.header(HttpHeaders.RetryAfter, "5")
            call.respondHtml(HttpStatusCode.ServiceUnavailable) { errorPage("Too many visitors. Please try again.") }
        }
        exception<Throwable> { call, cause ->
            println("${call.request.local.uri} failed: ${cause.stackTraceToString()}")
            call.respondHtml(HttpStatusCode.InternalServerError) { errorPage("An internal server error occurred.") }
        }
    }

    routing {
        get("/") { call.respondHtml { welcomePage() } }
        get("/oups") { error("Expected: this page shows what happens when an exception is thrown") }
        vetRoutes()
        ownerRoutes()
    }
}
