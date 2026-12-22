package dev.gwunderlabs.workerkt

/** What a route handler can use: the request, its path parameters and the Worker's bindings. */
@WorkerDsl
public class RouteContext internal constructor(
    public val request: Request,
    public val env: Env,
    public val ctx: Context,
    private val params: Map<String, String>,
) {
    /** The value matched by `:name` or `*name` in the route's pattern. */
    public fun param(name: String): String =
        params[name] ?: error("The route has no parameter called '$name'.")
}

public typealias RouteHandler = suspend RouteContext.() -> Response

/**
 * Routes requests by method and path. Patterns can hold parameters (`/books/:id`) and end in a
 * wildcard segment (`*path`) that matches the rest of the path. Literal segments win over parameters, and parameters over wildcards,
 * whatever the order of registration.
 */
@WorkerDsl
public class Router {
    private class Route(val method: String, val segments: List<String>, val handler: RouteHandler) {
        /** Compares segment by segment: literal, then parameter, then wildcard. */
        val rank: String = segments.joinToString("") {
            when {
                it.startsWith("*") -> "2"
                it.startsWith(":") -> "1"
                else -> "0"
            }
        }

        fun match(path: List<String>): Map<String, String>? {
            val params = mutableMapOf<String, String>()
            segments.forEachIndexed { i, segment ->
                if (segment.startsWith("*")) {
                    if (i >= path.size) return null
                    params[segment.drop(1)] = path.drop(i).joinToString("/")
                    return params
                }
                val value = path.getOrNull(i) ?: return null
                when {
                    !segment.startsWith(":") -> if (segment != value) return null
                    value.isEmpty() -> return null
                    else -> params[segment.drop(1)] = value
                }
            }
            return params.takeIf { path.size == segments.size }
        }
    }

    private val routes = mutableListOf<Route>()
    private var fallback: RouteHandler? = null

    public fun get(pattern: String, handler: RouteHandler): Unit = on("GET", pattern, handler)
    public fun post(pattern: String, handler: RouteHandler): Unit = on("POST", pattern, handler)
    public fun put(pattern: String, handler: RouteHandler): Unit = on("PUT", pattern, handler)
    public fun patch(pattern: String, handler: RouteHandler): Unit = on("PATCH", pattern, handler)
    public fun delete(pattern: String, handler: RouteHandler): Unit = on("DELETE", pattern, handler)
    public fun head(pattern: String, handler: RouteHandler): Unit = on("HEAD", pattern, handler)
    public fun options(pattern: String, handler: RouteHandler): Unit = on("OPTIONS", pattern, handler)

    /** Handles the methods that have no route of their own for the path. */
    public fun any(pattern: String, handler: RouteHandler): Unit = on(ANY, pattern, handler)

    /** Handles the requests that no other route matches, instead of answering with 404 or 405. */
    public fun fallback(handler: RouteHandler) { fallback = handler }

    public fun on(method: String, pattern: String, handler: RouteHandler) {
        require(pattern.startsWith("/")) { "Route pattern '$pattern' must start with '/'." }
        val segments = pattern.split("/")
        require(segments.dropLast(1).none { it.startsWith("*") }) {
            "The wildcard in route pattern '$pattern' must be its last segment."
        }
        routes += Route(method, segments, handler)
        routes.sortBy { it.rank }
    }

    /** Answers [request] with the matching route, or with 404 or 405. */
    public suspend fun handle(request: Request, env: Env, ctx: Context): Response {
        val path = request.path.split("/").map(::decodeSegment)
        val matches = routes.mapNotNull { route -> route.match(path)?.let { route to it } }
        val match = matches.firstOrNull { (route) -> route.method == request.method }
            ?: matches.firstOrNull { (route) -> route.method == ANY }
        if (match != null) {
            val (route, params) = match
            return route.handler(RouteContext(request, env, ctx, params))
        }
        fallback?.let { return it(RouteContext(request, env, ctx, emptyMap())) }
        if (matches.isEmpty()) return Response.error("Not Found", 404)
        return Response.error("Method Not Allowed", 405)
            .withHeader("allow", matches.map { (route) -> route.method }.distinct().joinToString(", "))
    }

    private fun decodeSegment(segment: String): String = try {
        decodeURIComponent(segment)
    } catch (e: Throwable) {
        throw HttpException(400, "Malformed URL path", e)
    }
}

private const val ANY = "*"

private external fun decodeURIComponent(value: String): String
