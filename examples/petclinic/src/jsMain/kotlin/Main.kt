import dev.gwunderlabs.workerkt.D1Exception
import dev.gwunderlabs.workerkt.d1
import dev.gwunderlabs.workerkt.ktor.env
import dev.gwunderlabs.workerkt.ktor.ktor
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.html.HTML
import kotlinx.serialization.Serializable

@Serializable
class Vets(val vetList: List<Vet>)

/** [Spring PetClinic](https://github.com/spring-projects/spring-petclinic) with Ktor and D1. */
@JsExport.Default
fun app() = ktor {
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

        get("/vets") { call.respond(Vets(call.clinic.vets())) }
        get("/vets.html") {
            val pages = call.clinic.vets().chunked(PAGE_SIZE)
            val number = call.pageNumber
            val vets = pages.getOrNull(number - 1) ?: return@get call.respondRedirect("/vets.html")
            call.respondHtml { vetsPage(vets, number, pages.size) }
        }

        route("/owners") {
            get("/find") { call.respondHtml { findOwnersPage() } }
            get {
                val lastName = call.request.queryParameters["lastName"].orEmpty().trim()
                val page = call.clinic.findOwners(lastName, call.pageNumber)
                when {
                    page.number > page.total -> call.respondRedirect {
                        parameters.clear()
                        parameters["lastName"] = lastName
                    }
                    page.owners.isEmpty() ->
                        call.respondHtml { findOwnersPage(lastName, mapOf("lastName" to "has not been found")) }
                    page.total == 1 && page.owners.size == 1 -> call.respondRedirect("/owners/${page.owners[0].id}")
                    else -> call.respondHtml { ownersPage(page, lastName) }
                }
            }

            get("/new") { call.respondHtml { ownerFormPage(isNew = true, OwnerForm()) } }
            post("/new") {
                val form = OwnerForm(call.receiveParameters())
                val errors = form.errors()
                if (errors.isNotEmpty()) return@post call.invalid { ownerFormPage(isNew = true, form, errors) }
                call.done(call.clinic.addOwner(form), "New Owner Created")
            }
        }

        route("/owners/{ownerId}") {
            get {
                val details = call.clinic.ownerDetails(call.id("ownerId")) ?: throw NotFoundException()
                val message = call.request.cookies[MESSAGE]
                if (message != null) call.setMessage("", maxAge = 0)
                call.respondHtml { ownerPage(details, message) }
            }

            get("/edit") {
                val owner = call.clinic.owner(call.id("ownerId")) ?: throw NotFoundException()
                call.respondHtml { ownerFormPage(isNew = false, OwnerForm(owner)) }
            }
            post("/edit") {
                val form = OwnerForm(call.receiveParameters())
                val errors = form.errors()
                if (errors.isNotEmpty()) return@post call.invalid { ownerFormPage(isNew = false, form, errors) }
                val id = call.id("ownerId")
                if (!call.clinic.updateOwner(id, form)) throw NotFoundException()
                call.done(id, "Owner Values Updated")
            }

            get("/pets/new") {
                val (details, types) = call.ownerAndTypes()
                call.respondHtml { petFormPage(isNew = true, details.owner, types, PetForm()) }
            }
            post("/pets/new") {
                val (details, types) = call.ownerAndTypes()
                val form = PetForm(call.receiveParameters())
                val errors = form.errors(details, types, petId = null)
                if (errors.isNotEmpty()) {
                    return@post call.invalid { petFormPage(isNew = true, details.owner, types, form, errors) }
                }
                call.clinic.addPet(details.owner.id, form)
                call.done(details.owner.id, "New Pet has been Added")
            }

            get("/pets/{petId}/edit") {
                val (details, types) = call.ownerAndTypes()
                val pet = call.petOf(details)
                call.respondHtml { petFormPage(isNew = false, details.owner, types, PetForm(pet)) }
            }
            post("/pets/{petId}/edit") {
                val (details, types) = call.ownerAndTypes()
                val pet = call.petOf(details)
                val form = PetForm(call.receiveParameters())
                val errors = form.errors(details, types, pet.id)
                if (errors.isNotEmpty()) {
                    return@post call.invalid { petFormPage(isNew = false, details.owner, types, form, errors) }
                }
                call.clinic.updatePet(details.owner.id, pet.id, form)
                call.done(details.owner.id, "Pet details has been edited")
            }

            get("/pets/{petId}/visits/new") {
                val details = call.clinic.ownerDetails(call.id("ownerId")) ?: throw NotFoundException()
                val pet = call.petOf(details)
                call.respondHtml { visitFormPage(details, pet, VisitForm()) }
            }
            post("/pets/{petId}/visits/new") {
                val details = call.clinic.ownerDetails(call.id("ownerId")) ?: throw NotFoundException()
                val pet = call.petOf(details)
                val form = VisitForm(call.receiveParameters())
                val errors = form.errors()
                if (errors.isNotEmpty()) return@post call.invalid { visitFormPage(details, pet, form, errors) }
                call.clinic.addVisit(pet.id, form)
                call.done(details.owner.id, "Your visit has been booked")
            }
        }
    }
}

/** The cookie that carries a message to the page after a redirect. */
private const val MESSAGE = "message"

private val ApplicationCall.clinic get() = Clinic(env.d1("DB"))

private val ApplicationCall.pageNumber: Int
    get() = request.queryParameters["page"]?.toIntOrNull()?.coerceIn(1, 1_000_000) ?: 1

private fun ApplicationCall.id(name: String): Long = parameters[name]?.toLongOrNull() ?: throw NotFoundException()

private suspend fun ApplicationCall.ownerAndTypes() = clinic.ownerAndTypes(id("ownerId")) ?: throw NotFoundException()

private fun ApplicationCall.petOf(details: OwnerDetails): Pet {
    val id = id("petId")
    return details.pets.find { it.id == id } ?: throw NotFoundException()
}

private suspend fun ApplicationCall.invalid(page: HTML.() -> Unit) =
    respondHtml(HttpStatusCode.UnprocessableEntity) { page() }

private suspend fun ApplicationCall.done(ownerId: Long, message: String) {
    setMessage(message, maxAge = 60)
    respondRedirect("/owners/$ownerId")
}

private fun ApplicationCall.setMessage(text: String, maxAge: Long) =
    response.cookies.append(MESSAGE, text, maxAge = maxAge, path = "/owners", httpOnly = true)
