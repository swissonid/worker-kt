import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** SQLite in memory, set up with the same migration as D1. Like D1, it runs one batch after another. */
class Sqlite : Database {
    private val connection = DriverManager.getConnection("jdbc:sqlite::memory:")
    private val mutex = Mutex()

    init {
        val migration = checkNotNull(Sqlite::class.java.getResource("/migrations/0001_create_petclinic.sql")).readText()
        connection.createStatement().use { it.executeUpdate(migration) }
        connection.autoCommit = false
    }

    override suspend fun batch(vararg queries: Query): List<QueryResult> = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                queries.map { query -> connection.prepareStatement(query.sql).use { it.run(query.args) } }
                    .also { connection.commit() }
            } catch (e: Throwable) {
                connection.rollback()
                throw e
            }
        }
    }

    private fun PreparedStatement.run(args: Array<out Any?>): QueryResult {
        args.forEachIndexed { index, value -> setObject(index + 1, value) }
        if (execute()) return Result(resultSet.use { it.toJson() }, changes = 0, lastRowId = 0)
        val changes = updateCount
        val id = connection.createStatement().use { it.executeQuery("SELECT last_insert_rowid()").getLong(1) }
        return Result(emptyList(), changes, id)
    }

    private class Result(
        private val rows: List<JsonObject>,
        override val changes: Int,
        override val lastRowId: Long,
    ) : QueryResult {
        override fun <T> rows(deserializer: DeserializationStrategy<T>) =
            rows.map { json.decodeFromJsonElement(deserializer, it) }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }

        fun ResultSet.toJson(): List<JsonObject> = buildList {
            val columns = 1..metaData.columnCount
            while (next()) add(JsonObject(columns.associate { metaData.getColumnLabel(it) to toJson(getObject(it)) }))
        }

        fun toJson(value: Any?): JsonElement = when (value) {
            null -> JsonNull
            is Number -> JsonPrimitive(value)
            else -> JsonPrimitive(value.toString())
        }
    }
}
