import io.ktor.http.encodeURLParameter
import kotlinx.html.*

private enum class Menu(val path: String, val title: String) {
    HOME("/", "Home"),
    OWNERS("/owners/find", "Find Owners"),
    VETS("/vets.html", "Veterinarians"),
    ERROR("/oups", "Error"),
}

private fun HTML.page(menu: Menu?, heading: String, content: MAIN.() -> Unit) {
    lang = "en"
    head {
        meta(charset = "utf-8")
        meta("viewport", "width=device-width, initial-scale=1")
        title("$heading · PetClinic")
        link("/petclinic.css", "stylesheet")
        link("data:,", "icon")
    }
    body {
        nav {
            a("/", classes = "brand") { +"🐾 PetClinic" }
            for (entry in Menu.entries) {
                a(entry.path) {
                    if (entry == menu) attributes["aria-current"] = "page"
                    +entry.title
                }
            }
        }
        main {
            h1 { +heading }
            content()
        }
        footer {
            +"A demo with made-up data that everyone can read and change. Please don't enter anything personal. "
            +"Kotlin and Ktor on Cloudflare Workers, after "
            a("https://github.com/spring-projects/spring-petclinic") { +"Spring PetClinic" }
            +"."
        }
    }
}

fun HTML.welcomePage() = page(Menu.HOME, "Welcome") {
    p { +"Look up the owners of our patients, register pets and book visits, or meet our veterinarians." }
    a("/owners/find", classes = "button") { +"Find Owners" }
    a("/vets.html", classes = "button") { +"Veterinarians" }
}

fun HTML.errorPage(message: String) = page(null, "Something happened...") { p { +message } }

fun HTML.findOwnersPage(lastName: String = "", errors: Errors = emptyMap()) = page(Menu.OWNERS, "Find Owners") {
    form("/owners", method = FormMethod.get) {
        field("Last Name", "lastName", lastName, errors)
        submit("Find Owner")
        a("/owners/new", classes = "button") { +"Add Owner" }
    }
}

fun HTML.ownersPage(page: OwnerPage, lastName: String) = page(Menu.OWNERS, "Owners") {
    dataTable("Name", "Address", "City", "Telephone", "Pets") {
        for (owner in page.owners) tr {
            td { a("/owners/${owner.id}") { +owner.name } }
            td { +owner.address }
            td { +owner.city }
            td { +owner.telephone }
            td { +owner.pets.orEmpty() }
        }
    }
    pages(page.number, page.total) { "/owners?page=$it&lastName=${lastName.encodeURLParameter()}" }
}

fun HTML.ownerPage(details: OwnerDetails, message: String?) = page(Menu.OWNERS, "Owner Information") {
    val owner = details.owner
    if (message != null) p("message") { +message }
    table {
        row("Name", owner.name)
        row("Address", owner.address)
        row("City", owner.city)
        row("Telephone", owner.telephone)
    }
    a("/owners/${owner.id}/edit", classes = "button") { +"Edit Owner" }
    a("/owners/${owner.id}/pets/new", classes = "button") { +"Add New Pet" }

    h2 { +"Pets and Visits" }
    for (pet in details.pets) div("scroll") {
        table {
            tr {
                td {
                    dl {
                        dt { +"Name" }
                        dd { +pet.name }
                        dt { +"Birth Date" }
                        dd { +pet.birthDate }
                        dt { +"Type" }
                        dd { +pet.type }
                    }
                }
                td {
                    visits(details.visits(pet))
                    a("/owners/${owner.id}/pets/${pet.id}/edit") { +"Edit Pet" }
                    +" · "
                    a("/owners/${owner.id}/pets/${pet.id}/visits/new") { +"Add Visit" }
                }
            }
        }
    }
}

fun HTML.ownerFormPage(isNew: Boolean, form: OwnerForm, errors: Errors = emptyMap()) =
    page(Menu.OWNERS, if (isNew) "New Owner" else "Owner") {
        form(method = FormMethod.post) {
            field("First Name", "firstName", form.firstName, errors)
            field("Last Name", "lastName", form.lastName, errors)
            field("Address", "address", form.address, errors)
            field("City", "city", form.city, errors)
            field("Telephone", "telephone", form.telephone, errors, InputType.tel)
            submit(if (isNew) "Add Owner" else "Update Owner")
        }
    }

fun HTML.petFormPage(isNew: Boolean, owner: Owner, types: List<PetType>, form: PetForm, errors: Errors = emptyMap()) =
    page(Menu.OWNERS, if (isNew) "New Pet" else "Pet") {
        p { +"Owner: ${owner.name}" }
        form(method = FormMethod.post) {
            field("Name", "name", form.name, errors)
            field("Birth Date", "birthDate", form.birthDate, errors, InputType.date)
            label {
                +"Type"
                select {
                    name = "type"
                    for (type in types) option {
                        value = "${type.id}"
                        selected = type.id == form.typeId
                        +type.name
                    }
                }
                error("type", errors)
            }
            submit(if (isNew) "Add Pet" else "Update Pet")
        }
    }

fun HTML.visitFormPage(details: OwnerDetails, pet: Pet, form: VisitForm, errors: Errors = emptyMap()) =
    page(Menu.OWNERS, "New Visit") {
        dataTable("Name", "Birth Date", "Type", "Owner") {
            tr {
                td { +pet.name }
                td { +pet.birthDate }
                td { +pet.type }
                td { +details.owner.name }
            }
        }
        form(method = FormMethod.post) {
            field("Date", "date", form.date, errors, InputType.date)
            field("Description", "description", form.description, errors)
            submit("Add Visit")
        }
        h2 { +"Previous Visits" }
        visits(details.visits(pet))
    }

fun HTML.vetsPage(vets: List<Vet>, number: Int, total: Int) = page(Menu.VETS, "Veterinarians") {
    dataTable("Name", "Specialties") {
        for (vet in vets) tr {
            td { +vet.name }
            td { +vet.specialties.joinToString { it.name }.ifEmpty { "none" } }
        }
    }
    pages(number, total) { "/vets.html?page=$it" }
}

private fun FlowContent.dataTable(vararg columns: String, rows: TBODY.() -> Unit) = div("scroll") {
    table {
        thead { tr { columns.forEach { th { +it } } } }
        tbody { rows() }
    }
}

private fun FlowContent.visits(visits: List<Visit>) = dataTable("Visit Date", "Description") {
    for (visit in visits) tr {
        td { +visit.date }
        td { +visit.description }
    }
}

private fun TABLE.row(title: String, value: String) = tr {
    th { +title }
    td { +value }
}

private fun FlowContent.pages(current: Int, total: Int, link: (Int) -> String) {
    if (total == 1) return
    p {
        +"Pages: "
        for (number in 1..total) {
            if (number == current) b { +"$number" } else a(link(number)) { +"$number" }
            +" "
        }
    }
}

private fun FORM.field(
    title: String,
    name: String,
    value: String,
    errors: Errors,
    type: InputType = InputType.text,
) = label {
    +title
    input(type, name = name) {
        this.value = value
        if (name in errors) attributes["aria-invalid"] = "true"
    }
    error(name, errors)
}

private fun LABEL.error(name: String, errors: Errors) {
    errors[name]?.let { span("error") { +it } }
}

private fun FORM.submit(title: String) = button(type = ButtonType.submit, classes = "button") { +title }
