import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.serializer

/** The only thing the application needs from the platform it runs on: an SQLite database. */
interface Database {
    /** Runs [queries] in one transaction, and returns the result of each. */
    suspend fun batch(vararg queries: Query): List<QueryResult>
}

/** [args] are bound to the `?` placeholders in [sql]. */
class Query(val sql: String, vararg val args: Any?)

interface QueryResult {
    val changes: Int
    val lastRowId: Long
    fun <T> rows(deserializer: DeserializationStrategy<T>): List<T>
}

inline fun <reified T> QueryResult.rows(): List<T> = rows(serializer<T>())

suspend fun Database.run(sql: String, vararg args: Any?): QueryResult = batch(Query(sql, *args)).single()

/** The database refuses queries for now, because there are too many. */
class DatabaseBusyException(cause: Throwable) : Exception(cause.message, cause)
