package dev.gwunderlabs.workerkt

/** The [cache](https://developers.cloudflare.com/workers/runtime-apis/cache/) of the current data center. */
public class Cache private constructor(private val open: suspend () -> dynamic) {
    /** The cached response, or null. Unless [ignoreMethod], only `GET` requests match. */
    public suspend fun get(request: Request, ignoreMethod: Boolean = false): Response? = match(request.raw, ignoreMethod)

    public suspend fun get(url: String): Response? = match(url, false)

    /** Stores [response], consuming its body. How long depends on its `cache-control` header. */
    public suspend fun put(request: Request, response: Response) { awaitJs<Unit>(open().put(request.raw, response.raw)) }

    public suspend fun put(url: String, response: Response) { awaitJs<Unit>(open().put(url, response.raw)) }

    /** Deletes the response and returns whether there was one. */
    public suspend fun delete(request: Request, ignoreMethod: Boolean = false): Boolean =
        awaitJs(open().delete(request.raw, jsObject("ignoreMethod" to ignoreMethod)))

    public suspend fun delete(url: String): Boolean = awaitJs(open().delete(url))

    private suspend fun match(key: Any, ignoreMethod: Boolean): Response? =
        awaitJs<JsResponse?>(open().match(key, jsObject("ignoreMethod" to ignoreMethod)))?.let(::Response)

    public companion object {
        /** The cache that `fetch` uses too. */
        public val default: Cache = Cache { js("caches").default }

        /** A separate cache called [name]. */
        public fun named(name: String): Cache = Cache { awaitJs<dynamic>(js("caches").open(name)) }
    }
}
