package dev.gwunderlabs.workerkt

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.serializer

/** The SQLite database inside a Durable Object. Queries run synchronously, without network access. */
public class SqlStorage internal constructor(private val raw: dynamic) {
    /** The size of the database in bytes. */
    public val databaseSize: Long get() = raw.databaseSize.unsafeCast<Double>().toLong()

    /** Runs [sql], binding [args] to its `?` placeholders in order. */
    public fun exec(sql: String, vararg args: Any?): SqlCursor {
        val values = arrayOf<Any?>(sql, *Array(args.size) { toSqlValue(args[it]) })
        return SqlCursor(raw.exec.apply(raw, values))
    }
}

/** The result of a query. The rows can be read once. */
public class SqlCursor internal constructor(@PublishedApi internal val raw: dynamic) {
    public val columnNames: List<String> get() = raw.columnNames.unsafeCast<Array<String>>().toList()
    public val rowsRead: Int get() = raw.rowsRead.unsafeCast<Int>()
    public val rowsWritten: Int get() = raw.rowsWritten.unsafeCast<Int>()

    /** The remaining rows. */
    public inline fun <reified T> toList(): List<T> = asSequence<T>().toList()

    /** The only row. Throws if there are none or several. */
    public inline fun <reified T> one(): T = decodeRow(serializer<T>(), raw.one())

    /** The remaining rows, each read when the sequence gets to it. */
    public inline fun <reified T> asSequence(): Sequence<T> = asSequence(serializer<T>())

    /** The remaining rows as lists of values: numbers, strings, byte arrays and nulls. */
    public fun rawSequence(): Sequence<List<Any?>> = iterate(raw.raw()) { row ->
        row.unsafeCast<Array<dynamic>>().map { if (isJsInstance(it, "ArrayBuffer")) jsToByteArray(it) else it }
    }

    @PublishedApi
    internal fun <T> asSequence(deserializer: DeserializationStrategy<T>): Sequence<T> =
        iterate(raw) { decodeRow(deserializer, it) }

    // Not built with sequence { }, which would end for good at the first row that cannot be decoded.
    private fun <T> iterate(rows: dynamic, decode: (dynamic) -> T): Sequence<T> = object : Iterator<T> {
        private var next: dynamic = null

        override fun hasNext(): Boolean {
            if (next == null) next = rows.next()
            return !next.done.unsafeCast<Boolean>()
        }

        override fun next(): T {
            if (!hasNext()) throw NoSuchElementException()
            val row = next.value
            next = null
            return decode(row)
        }
    }.asSequence()
}
