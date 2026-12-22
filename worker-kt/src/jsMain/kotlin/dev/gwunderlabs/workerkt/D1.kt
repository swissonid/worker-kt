package dev.gwunderlabs.workerkt

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer

/** A query D1 rejected, for example because of a syntax error or a violated constraint. */
public class D1Exception(message: String, cause: Throwable) : RuntimeException(message, cause)

/** What a [D1Database] and a [D1Session] can both do. */
public abstract class D1Queries internal constructor(internal val raw: dynamic) {
    /** Prepares [sql], binding [args] to its `?` placeholders in order. */
    public fun prepare(sql: String, vararg args: Any?): D1Statement {
        val statement = D1Statement(raw.prepare(sql))
        return if (args.isEmpty()) statement else statement.bind(*args)
    }

    /** Runs [statements] in one transaction: if one fails, none of them take effect. */
    public suspend fun batch(statements: List<D1Statement>): List<D1Result> =
        d1Query<Array<dynamic>> { raw.batch(statements.map { it.raw }.toTypedArray()) }.map { D1Result(it) }

    public suspend fun batch(vararg statements: D1Statement): List<D1Result> = batch(statements.asList())
}

/** A [D1](https://developers.cloudflare.com/d1/) database. */
public class D1Database internal constructor(raw: dynamic) : D1Queries(raw) {
    /** Runs SQL without parameters, one statement per line. Meant for maintenance, not for requests. */
    public suspend fun exec(sql: String): D1ExecResult =
        decodeJs(D1ExecResult.serializer(), d1Query<dynamic> { raw.exec(sql) })

    /**
     * Starts a session, whose queries may use read replicas and still see their own earlier writes.
     * [constraint] is `first-unconstrained` (the default), `first-primary` for the latest data, or the
     * bookmark of an earlier session to continue from.
     */
    public fun session(constraint: String? = null): D1Session = D1Session(raw.withSession(constraint ?: undefined))

    /** The database as an SQLite file. Only for databases of D1's alpha version. */
    public suspend fun dump(): ByteArray = jsToByteArray(d1Query<dynamic> { raw.dump() })
}

public class D1Session internal constructor(raw: dynamic) : D1Queries(raw) {
    /** The state of the database this session has seen, or null before its first query. */
    public val bookmark: String? get() = raw.getBookmark().unsafeCast<String?>()

    public companion object {
        public const val FIRST_PRIMARY: String = "first-primary"
        public const val FIRST_UNCONSTRAINED: String = "first-unconstrained"
    }
}

public class D1Statement internal constructor(internal val raw: dynamic) {
    /** This statement with [args] bound to its `?` placeholders in order. */
    public fun bind(vararg args: Any?): D1Statement =
        D1Statement(raw.bind.apply(raw, Array(args.size) { toSqlValue(args[it]) }))

    /** The first row, or null if there is none. */
    public suspend inline fun <reified T : Any> first(): T? = first(serializer<T>())

    /** The value of [column] in the first row, or null if there is no row or no value. */
    public suspend inline fun <reified T : Any> first(column: String): T? = first(serializer<T>(), column)

    /** All rows. */
    public suspend inline fun <reified T> all(): List<T> = run().results<T>()

    /** Runs the statement and returns its rows together with what D1 reports about it. */
    public suspend fun run(): D1Result = D1Result(d1Query { raw.run() })

    /** All rows as lists of values. */
    public suspend fun raw(): List<List<Any?>> =
        d1Query<Array<Array<Any?>>> { raw.raw() }.map { it.toList() }

    /** The names of the columns, and all rows as lists of values. */
    public suspend fun rawWithColumnNames(): Pair<List<String>, List<List<Any?>>> {
        val rows = d1Query<Array<Array<Any?>>> { raw.raw(jsObject("columnNames" to true)) }.map { it.toList() }
        return rows.first().map { it.toString() } to rows.drop(1)
    }

    @PublishedApi
    internal suspend fun <T : Any> first(deserializer: DeserializationStrategy<T>): T? {
        val row = d1Query<dynamic> { raw.first() }
        return if (row == null) null else decodeRow(deserializer, row)
    }

    @PublishedApi
    internal suspend fun <T : Any> first(deserializer: DeserializationStrategy<T>, column: String): T? {
        val value = d1Query<dynamic> { raw.first(column) }
        return if (value == null) null else decodeJs(deserializer, value)
    }
}

public class D1Result internal constructor(@PublishedApi internal val raw: dynamic) {
    public val meta: D1Meta get() = decodeJs(D1Meta.serializer(), raw.meta)

    public inline fun <reified T> results(): List<T> = results(serializer<T>())

    @PublishedApi
    internal fun <T> results(deserializer: DeserializationStrategy<T>): List<T> =
        raw.results.unsafeCast<Array<dynamic>?>().orEmpty().map { decodeRow(deserializer, it) }
}

/** What D1 reports about an executed statement. */
@Serializable
public data class D1Meta(
    val changes: Int = 0,
    @SerialName("last_row_id") val lastRowId: Long = 0,
    @SerialName("rows_read") val rowsRead: Int = 0,
    @SerialName("rows_written") val rowsWritten: Int = 0,
    @SerialName("changed_db") val changedDb: Boolean = false,
    @SerialName("size_after") val sizeAfter: Long = 0,
    /** Milliseconds. */
    val duration: Double = 0.0,
)

@Serializable
public data class D1ExecResult(
    val count: Int = 0,
    /** Milliseconds. */
    val duration: Double = 0.0,
)

private suspend fun <T> d1Query(block: () -> dynamic): T = try {
    awaitJs(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    throw D1Exception(e.message ?: "D1 query failed", e)
}
