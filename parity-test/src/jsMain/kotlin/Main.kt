// Ported to Kotlin from the test Worker of https://github.com/cloudflare/workers-rs, licensed under Apache-2.0.

import dev.gwunderlabs.workerkt.*

/**
 * A port of https://github.com/cloudflare/workers-rs/tree/main/test, with the same routes and answers, so
 * that the integration tests of workers-rs can run against it.
 */
@JsExport.Default
fun app() = worker {
    exposeErrors = true

    routes {
        requestRoutes()
        fetchRoutes()
        cacheRoutes()
        webSocketRoutes()
        socketRoutes()
        durableObjectRoutes()
        sqlRoutes()
        tracingRoutes()
        d1Routes()
        kvRoutes()
        r2Routes()
        queueRoutes()
        emailRoutes()
        bindingRoutes()
        options("/*catchall") { Response.text(request.path) }
    }

    queue { batch, _, _ -> consume(batch) }
    connect { socket, _, _ -> answer(socket) }
    connectUdp { socket, _, _ -> while (true) socket.send(socket.receive() ?: break) }
}

/** The answer of the handlers that check their results themselves. */
fun checked(answer: String = "ok", block: () -> Unit): Response {
    block()
    return Response.text(answer)
}

fun <T> expect(expected: T, actual: T) = check(expected == actual) { "Expected <$expected>, but was <$actual>" }
