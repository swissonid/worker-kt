import dev.gwunderlabs.workerkt.D1Database
import dev.gwunderlabs.workerkt.D1Exception
import dev.gwunderlabs.workerkt.D1Result
import kotlinx.serialization.DeserializationStrategy

class D1(private val db: D1Database) : Database {
    override suspend fun batch(vararg queries: Query): List<QueryResult> = try {
        db.batch(queries.map { db.prepare(it.sql, *it.args) }).map(::Result)
    } catch (e: D1Exception) {
        // One database only handles so many queries at a time, and refuses the rest.
        throw if ("overloaded" in e.message.orEmpty()) DatabaseBusyException(e) else e
    }

    private class Result(private val result: D1Result) : QueryResult {
        override val changes get() = result.meta.changes
        override val lastRowId get() = result.meta.lastRowId
        override fun <T> rows(deserializer: DeserializationStrategy<T>) = result.results(deserializer)
    }
}
