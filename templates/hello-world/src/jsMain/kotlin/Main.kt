import dev.gwunderlabs.workerkt.*

@JsExport.Default
fun app() = routes {
    get("/") { Response.text("Hello, World!") }
    get("/hello/:name") { Response.text("Hello, ${param("name")}!") }
}
