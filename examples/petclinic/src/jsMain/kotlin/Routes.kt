import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.html.HTML
import kotlinx.serialization.Serializable
import org.koin.ktor.ext.inject

@Serializable
class Vets(val vetList: List<Vet>)

fun Route.vetRoutes() {
    val vets by inject<VetRepository>()

    get("/vets") { call.respond(Vets(vets.all())) }
    get("/vets.html") {
        val pages = vets.all().chunked(PAGE_SIZE)
        val number = call.pageNumber
        val page = pages.getOrNull(number - 1) ?: return@get call.respondRedirect("/vets.html")
        call.respondHtml { vetsPage(page, number, pages.size) }
    }
}

fun Route.ownerRoutes() {
    val owners by inject<OwnerRepository>()

    route("/owners") {
        get("/find") { call.respondHtml { findOwnersPage() } }
        get {
            val lastName = call.request.queryParameters["lastName"].orEmpty().trim()
            val page = owners.find(lastName, call.pageNumber)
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
            call.done(owners.add(form), "New Owner Created")
        }
    }

    route("/owners/{ownerId}") {
        get {
            val details = owners.details(call.id("ownerId")) ?: throw NotFoundException()
            val message = call.request.cookies[MESSAGE]
            if (message != null) call.setMessage("", maxAge = 0)
            call.respondHtml { ownerPage(details, message) }
        }

        get("/edit") {
            val owner = owners.get(call.id("ownerId")) ?: throw NotFoundException()
            call.respondHtml { ownerFormPage(isNew = false, OwnerForm(owner)) }
        }
        post("/edit") {
            val form = OwnerForm(call.receiveParameters())
            val errors = form.errors()
            if (errors.isNotEmpty()) return@post call.invalid { ownerFormPage(isNew = false, form, errors) }
            val id = call.id("ownerId")
            if (!owners.update(id, form)) throw NotFoundException()
            call.done(id, "Owner Values Updated")
        }

        get("/pets/new") {
            val (details, types) = owners.detailsAndTypes(call.id("ownerId")) ?: throw NotFoundException()
            call.respondHtml { petFormPage(isNew = true, details.owner, types, PetForm()) }
        }
        post("/pets/new") {
            val (details, types) = owners.detailsAndTypes(call.id("ownerId")) ?: throw NotFoundException()
            val form = PetForm(call.receiveParameters())
            val errors = form.errors(details, types, petId = null)
            if (errors.isNotEmpty()) {
                return@post call.invalid { petFormPage(isNew = true, details.owner, types, form, errors) }
            }
            owners.addPet(details.owner.id, form)
            call.done(details.owner.id, "New Pet has been Added")
        }

        get("/pets/{petId}/edit") {
            val (details, types) = owners.detailsAndTypes(call.id("ownerId")) ?: throw NotFoundException()
            val pet = call.petOf(details)
            call.respondHtml { petFormPage(isNew = false, details.owner, types, PetForm(pet)) }
        }
        post("/pets/{petId}/edit") {
            val (details, types) = owners.detailsAndTypes(call.id("ownerId")) ?: throw NotFoundException()
            val pet = call.petOf(details)
            val form = PetForm(call.receiveParameters())
            val errors = form.errors(details, types, pet.id)
            if (errors.isNotEmpty()) {
                return@post call.invalid { petFormPage(isNew = false, details.owner, types, form, errors) }
            }
            owners.updatePet(details.owner.id, pet.id, form)
            call.done(details.owner.id, "Pet details has been edited")
        }

        get("/pets/{petId}/visits/new") {
            val details = owners.details(call.id("ownerId")) ?: throw NotFoundException()
            val pet = call.petOf(details)
            call.respondHtml { visitFormPage(details, pet, VisitForm()) }
        }
        post("/pets/{petId}/visits/new") {
            val details = owners.details(call.id("ownerId")) ?: throw NotFoundException()
            val pet = call.petOf(details)
            val form = VisitForm(call.receiveParameters())
            val errors = form.errors()
            if (errors.isNotEmpty()) return@post call.invalid { visitFormPage(details, pet, form, errors) }
            owners.addVisit(pet.id, form)
            call.done(details.owner.id, "Your visit has been booked")
        }
    }
}

/** The cookie that carries a message to the page after a redirect. */
private const val MESSAGE = "message"

private val ApplicationCall.pageNumber: Int
    get() = request.queryParameters["page"]?.toIntOrNull()?.coerceIn(1, 1_000_000) ?: 1

private fun ApplicationCall.id(name: String): Long = parameters[name]?.toLongOrNull() ?: throw NotFoundException()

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
