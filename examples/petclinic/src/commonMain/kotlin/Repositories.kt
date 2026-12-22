import kotlin.concurrent.Volatile
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val PAGE_SIZE = 5

/** Owners with their pets and visits. What belongs together is one batch, and so one trip to the database. */
class OwnerRepository(private val db: Database) {
    suspend fun find(lastName: String, page: Int): OwnerPage {
        val pattern = lastName.replace(Regex("""[\\%_]""")) { "\\" + it.value } + "%"
        val (count, rows) = db.batch(
            Query("""SELECT count(*) AS n FROM owners WHERE last_name LIKE ? ESCAPE '\'""", pattern),
            Query(
                """
                SELECT id, first_name || ' ' || last_name AS name, address, city, telephone,
                    (SELECT group_concat(name, ', ' ORDER BY name) FROM pets WHERE owner_id = owners.id) AS pets
                FROM owners WHERE last_name LIKE ? ESCAPE '\' ORDER BY id LIMIT ? OFFSET ?
                """,
                pattern, PAGE_SIZE, (page - 1) * PAGE_SIZE,
            ),
        )
        val owners = count.rows<Count>().single().n
        return OwnerPage(page, maxOf(1, (owners + PAGE_SIZE - 1) / PAGE_SIZE), rows.rows())
    }

    suspend fun get(id: Long): Owner? = db.batch(ownerById(id)).single().rows<Owner>().singleOrNull()

    suspend fun details(id: Long): OwnerDetails? {
        val (owner, pets, visits) = db.batch(ownerById(id), petsOf(id), visitsOf(id))
        return ownerDetails(owner, pets, visits)
    }

    /** An owner together with all types of pets, for the form of a pet. */
    suspend fun detailsAndTypes(id: Long): Pair<OwnerDetails, List<PetType>>? {
        val (owner, pets, visits, types) =
            db.batch(ownerById(id), petsOf(id), visitsOf(id), Query("SELECT id, name FROM types ORDER BY name"))
        return ownerDetails(owner, pets, visits)?.let { it to types.rows() }
    }

    suspend fun add(form: OwnerForm): Long = db.run(
        "INSERT INTO owners (first_name, last_name, address, city, telephone) VALUES (?, ?, ?, ?, ?)",
        form.firstName, form.lastName, form.address, form.city, form.telephone,
    ).lastRowId

    /** Returns whether the owner exists. */
    suspend fun update(id: Long, form: OwnerForm): Boolean = db.run(
        "UPDATE owners SET first_name = ?, last_name = ?, address = ?, city = ?, telephone = ? WHERE id = ?",
        form.firstName, form.lastName, form.address, form.city, form.telephone, id,
    ).changes > 0

    suspend fun addPet(ownerId: Long, form: PetForm) {
        db.run(
            "INSERT INTO pets (name, birth_date, type_id, owner_id) VALUES (?, ?, ?, ?)",
            form.name, form.birthDate, form.typeId, ownerId,
        )
    }

    suspend fun updatePet(ownerId: Long, petId: Long, form: PetForm) {
        db.run(
            "UPDATE pets SET name = ?, birth_date = ?, type_id = ? WHERE id = ? AND owner_id = ?",
            form.name, form.birthDate, form.typeId, petId, ownerId,
        )
    }

    suspend fun addVisit(petId: Long, form: VisitForm) {
        db.run(
            "INSERT INTO visits (pet_id, visit_date, description) VALUES (?, ?, ?)",
            petId, form.date, form.description,
        )
    }

    private fun ownerById(id: Long) = Query("SELECT * FROM owners WHERE id = ?", id)

    private fun petsOf(ownerId: Long) = Query(
        """
        SELECT pets.id, pets.name, birth_date, type_id, types.name AS type
        FROM pets JOIN types ON types.id = type_id WHERE owner_id = ? ORDER BY pets.name
        """,
        ownerId,
    )

    private fun visitsOf(ownerId: Long) = Query(
        """
        SELECT pet_id, visit_date, description
        FROM visits JOIN pets ON pets.id = pet_id WHERE owner_id = ? ORDER BY visit_date
        """,
        ownerId,
    )

    private fun ownerDetails(owner: QueryResult, pets: QueryResult, visits: QueryResult): OwnerDetails? =
        owner.rows<Owner>().singleOrNull()?.let { OwnerDetails(it, pets.rows(), visits.rows()) }

    @Serializable
    private class Count(val n: Int)
}

class VetRepository(private val db: Database) {
    @Volatile
    private var cached: List<Vet>? = null

    /** Nothing in the application changes the vets, so like in the original they are cached. */
    suspend fun all(): List<Vet> = cached ?: load().also { cached = it }

    private suspend fun load(): List<Vet> = db.run(
        """
        SELECT vets.id, first_name, last_name, specialties.id AS specialty_id, specialties.name AS specialty
        FROM vets
        LEFT JOIN vet_specialties ON vet_id = vets.id
        LEFT JOIN specialties ON specialties.id = specialty_id
        ORDER BY vets.id, specialties.name
        """,
    ).rows<VetRow>().groupBy { it.id }.map { (id, rows) ->
        Vet(id, rows[0].firstName, rows[0].lastName, rows.mapNotNull { row ->
            row.specialtyId?.let { Specialty(it, row.specialty!!) }
        })
    }

    @Serializable
    private class VetRow(
        val id: Long,
        @SerialName("first_name") val firstName: String,
        @SerialName("last_name") val lastName: String,
        @SerialName("specialty_id") val specialtyId: Long?,
        val specialty: String?,
    )
}
