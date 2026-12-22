import dev.gwunderlabs.workerkt.D1Database
import dev.gwunderlabs.workerkt.D1Result
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Owner(
    val id: Long,
    @SerialName("first_name") val firstName: String,
    @SerialName("last_name") val lastName: String,
    val address: String,
    val city: String,
    val telephone: String,
) {
    val name get() = "$firstName $lastName"
}

@Serializable
data class PetType(val id: Long, val name: String)

@Serializable
data class Pet(
    val id: Long,
    val name: String,
    @SerialName("birth_date") val birthDate: String,
    @SerialName("type_id") val typeId: Long,
    val type: String,
)

@Serializable
data class Visit(@SerialName("pet_id") val petId: Long, @SerialName("visit_date") val date: String, val description: String)

@Serializable
data class Specialty(val id: Long, val name: String)

@Serializable
data class Vet(val id: Long, val firstName: String, val lastName: String, val specialties: List<Specialty>) {
    val name get() = "$firstName $lastName"
}

class OwnerDetails(val owner: Owner, val pets: List<Pet>, private val visits: List<Visit>) {
    fun visits(pet: Pet) = visits.filter { it.petId == pet.id }
}

class OwnerPage(val number: Int, val total: Int, val owners: List<OwnerRow>)

/** An owner with the names of their pets. */
@Serializable
data class OwnerRow(
    val id: Long,
    val name: String,
    val address: String,
    val city: String,
    val telephone: String,
    val pets: String?,
)

const val PAGE_SIZE = 5

/** Everything the pages read and write. What belongs together is one batch, and so one trip to the database. */
class Clinic(private val db: D1Database) {
    suspend fun findOwners(lastName: String, page: Int): OwnerPage {
        val pattern = lastName.replace(Regex("""[\\%_]""")) { "\\" + it.value } + "%"
        val (count, rows) = db.batch(
            db.prepare("""SELECT count(*) AS n FROM owners WHERE last_name LIKE ? ESCAPE '\'""", pattern),
            db.prepare(
                """
                SELECT id, first_name || ' ' || last_name AS name, address, city, telephone,
                    (SELECT group_concat(name, ', ' ORDER BY name) FROM pets WHERE owner_id = owners.id) AS pets
                FROM owners WHERE last_name LIKE ? ESCAPE '\' ORDER BY id LIMIT ? OFFSET ?
                """,
                pattern, PAGE_SIZE, (page - 1) * PAGE_SIZE,
            ),
        )
        val owners = count.results<Count>().single().n
        return OwnerPage(page, maxOf(1, (owners + PAGE_SIZE - 1) / PAGE_SIZE), rows.results())
    }

    suspend fun owner(id: Long): Owner? = ownerById(id).first()

    suspend fun ownerDetails(id: Long): OwnerDetails? {
        val (owner, pets, visits) = db.batch(ownerById(id), petsOf(id), visitsOf(id))
        return details(owner, pets, visits)
    }

    /** An owner together with all types of pets, for the form of a pet. */
    suspend fun ownerAndTypes(id: Long): Pair<OwnerDetails, List<PetType>>? {
        val (owner, pets, visits, types) =
            db.batch(ownerById(id), petsOf(id), visitsOf(id), db.prepare("SELECT id, name FROM types ORDER BY name"))
        return details(owner, pets, visits)?.let { it to types.results() }
    }

    suspend fun addOwner(form: OwnerForm): Long = db.prepare(
        "INSERT INTO owners (first_name, last_name, address, city, telephone) VALUES (?, ?, ?, ?, ?)",
        form.firstName, form.lastName, form.address, form.city, form.telephone,
    ).run().meta.lastRowId

    /** Returns whether the owner exists. */
    suspend fun updateOwner(id: Long, form: OwnerForm): Boolean = db.prepare(
        "UPDATE owners SET first_name = ?, last_name = ?, address = ?, city = ?, telephone = ? WHERE id = ?",
        form.firstName, form.lastName, form.address, form.city, form.telephone, id,
    ).run().meta.changes > 0

    suspend fun addPet(ownerId: Long, form: PetForm) {
        db.prepare(
            "INSERT INTO pets (name, birth_date, type_id, owner_id) VALUES (?, ?, ?, ?)",
            form.name, form.birthDate, form.typeId, ownerId,
        ).run()
    }

    suspend fun updatePet(ownerId: Long, petId: Long, form: PetForm) {
        db.prepare(
            "UPDATE pets SET name = ?, birth_date = ?, type_id = ? WHERE id = ? AND owner_id = ?",
            form.name, form.birthDate, form.typeId, petId, ownerId,
        ).run()
    }

    suspend fun addVisit(petId: Long, form: VisitForm) {
        db.prepare(
            "INSERT INTO visits (pet_id, visit_date, description) VALUES (?, ?, ?)",
            petId, form.date, form.description,
        ).run()
    }

    /** Nothing in the application changes the vets, so like in the original they are cached. */
    suspend fun vets(): List<Vet> = cachedVets ?: loadVets().also { cachedVets = it }

    private suspend fun loadVets(): List<Vet> = db.prepare(
        """
        SELECT vets.id, first_name, last_name, specialties.id AS specialty_id, specialties.name AS specialty
        FROM vets
        LEFT JOIN vet_specialties ON vet_id = vets.id
        LEFT JOIN specialties ON specialties.id = specialty_id
        ORDER BY vets.id, specialties.name
        """,
    ).all<VetRow>().groupBy { it.id }.map { (id, rows) ->
        Vet(id, rows[0].firstName, rows[0].lastName, rows.mapNotNull { row ->
            row.specialtyId?.let { Specialty(it, row.specialty!!) }
        })
    }

    private fun ownerById(id: Long) = db.prepare("SELECT * FROM owners WHERE id = ?", id)

    private fun petsOf(ownerId: Long) = db.prepare(
        """
        SELECT pets.id, pets.name, birth_date, type_id, types.name AS type
        FROM pets JOIN types ON types.id = type_id WHERE owner_id = ? ORDER BY pets.name
        """,
        ownerId,
    )

    private fun visitsOf(ownerId: Long) = db.prepare(
        """
        SELECT pet_id, visit_date, description
        FROM visits JOIN pets ON pets.id = pet_id WHERE owner_id = ? ORDER BY visit_date
        """,
        ownerId,
    )

    private fun details(owner: D1Result, pets: D1Result, visits: D1Result): OwnerDetails? =
        owner.results<Owner>().singleOrNull()?.let { OwnerDetails(it, pets.results(), visits.results()) }

    @Serializable
    private class Count(val n: Int)

    @Serializable
    private class VetRow(
        val id: Long,
        @SerialName("first_name") val firstName: String,
        @SerialName("last_name") val lastName: String,
        @SerialName("specialty_id") val specialtyId: Long?,
        val specialty: String?,
    )

    private companion object {
        var cachedVets: List<Vet>? = null
    }
}
