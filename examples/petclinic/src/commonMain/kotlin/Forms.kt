import io.ktor.http.Parameters
import kotlin.time.Clock
import kotlin.time.Instant

/** What is wrong with a form, by the name of the field. */
typealias Errors = Map<String, String>

class OwnerForm(
    val firstName: String = "",
    val lastName: String = "",
    val address: String = "",
    val city: String = "",
    val telephone: String = "",
) {
    constructor(owner: Owner) : this(owner.firstName, owner.lastName, owner.address, owner.city, owner.telephone)

    constructor(form: Parameters) : this(
        form.text("firstName"), form.text("lastName"), form.text("address"), form.text("city"), form.text("telephone"),
    )

    fun errors(): Errors = buildMap {
        text("firstName", firstName, max = 30)
        text("lastName", lastName, max = 30)
        text("address", address, max = 255)
        text("city", city, max = 80)
        if (!Regex("[0-9]{10}").matches(telephone)) put("telephone", "must be a 10-digit number")
    }
}

class PetForm(val name: String = "", val birthDate: String = "", val typeId: Long? = null) {
    constructor(pet: Pet) : this(pet.name, pet.birthDate, pet.typeId)

    constructor(form: Parameters) : this(form.text("name"), form.text("birthDate"), form.text("type").toLongOrNull())

    /** [petId] is null for a new pet. */
    fun errors(owner: OwnerDetails, types: List<PetType>, petId: Long?): Errors = buildMap {
        text("name", name, max = 30)
        if (owner.pets.any { it.id != petId && it.name.equals(name, ignoreCase = true) }) {
            put("name", "is already in use")
        }
        if (!isDate(birthDate) || birthDate > today()) put("birthDate", "must be a date that is not in the future")
        if (types.none { it.id == typeId }) put("type", "is required")
    }
}

class VisitForm(val date: String = "", val description: String = "") {
    constructor(form: Parameters) : this(form.text("date"), form.text("description"))

    fun errors(): Errors = buildMap {
        if (!isDate(date) || date <= today()) put("date", "must be a date in the future")
        text("description", description, max = 255)
    }
}

/** Dates are ISO 8601 text, like in the database and in HTML forms, so they compare like text. */
private fun today(): String = Clock.System.now().toString().substringBefore('T')

private fun isDate(text: String) = text.length == 10 && Instant.parseOrNull("${text}T00:00:00Z") != null

private fun Parameters.text(name: String) = get(name).orEmpty().trim()

private fun MutableMap<String, String>.text(name: String, value: String, max: Int) {
    if (value.isEmpty()) put(name, "is required") else if (value.length > max) put(name, "must have at most $max characters")
}
