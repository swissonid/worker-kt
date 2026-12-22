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
