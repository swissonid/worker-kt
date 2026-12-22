import dev.gwunderlabs.workerkt.D1Database
import dev.gwunderlabs.workerkt.HttpException
import dev.gwunderlabs.workerkt.Response
import dev.gwunderlabs.workerkt.RouteContext
import dev.gwunderlabs.workerkt.d1
import dev.gwunderlabs.workerkt.routes
import kotlinx.serialization.Serializable

@Serializable
data class Book(val id: Long, val title: String, val author: String, val year: Int?)

@Serializable
data class BookInput(val title: String, val author: String, val year: Int? = null)

private const val INSERT = "INSERT INTO books (title, author, year) VALUES (?, ?, ?)"

@JsExport.Default
fun app() = routes {
    get("/books") {
        val author = request.query("author")
        val books = if (author == null) {
            db.prepare("SELECT * FROM books ORDER BY id")
        } else {
            db.prepare("SELECT * FROM books WHERE author = ? ORDER BY id", author)
        }
        Response.json(books.all<Book>())
    }

    get("/books/:id") {
        val book = db.prepare("SELECT * FROM books WHERE id = ?", id).first<Book>() ?: notFound()
        Response.json(book)
    }

    post("/books") {
        val input = request.json<BookInput>()
        val book = db.prepare("$INSERT RETURNING *", input.title, input.author, input.year).first<Book>()!!
        Response.json(book, status = 201).withHeader("location", "/books/${book.id}")
    }

    // All or nothing: the batch runs in one transaction.
    post("/books/import") {
        val books = request.json<List<BookInput>>()
        if (books.isEmpty()) throw HttpException(400, "Nothing to import")
        val results = db.batch(books.map { db.prepare(INSERT, it.title, it.author, it.year) })
        Response.json(mapOf("imported" to results.sumOf { it.meta.changes }), status = 201)
    }

    put("/books/:id") {
        val input = request.json<BookInput>()
        val book = db.prepare(
            "UPDATE books SET title = ?, author = ?, year = ? WHERE id = ? RETURNING *",
            input.title, input.author, input.year, id,
        ).first<Book>() ?: notFound()
        Response.json(book)
    }

    delete("/books/:id") {
        val result = db.prepare("DELETE FROM books WHERE id = ?", id).run()
        if (result.meta.changes == 0) notFound()
        Response.empty()
    }
}

private val RouteContext.db: D1Database get() = env.d1("DB")

private val RouteContext.id: Long
    get() = param("id").toLongOrNull() ?: throw HttpException(400, "The book id must be a number")

private fun notFound(): Nothing = throw HttpException(404, "Book not found")
