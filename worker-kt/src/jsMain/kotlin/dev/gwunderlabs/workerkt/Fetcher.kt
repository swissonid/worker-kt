package dev.gwunderlabs.workerkt

/** Something that answers requests without going over the internet, such as another Worker. */
public open class Fetcher internal constructor(internal val raw: dynamic) {
    public suspend fun fetch(request: Request): Response = Response(awaitJs<JsResponse>(raw.fetch(request.raw)))

    /** Requests [url], which has to be absolute. Its host reaches the target but selects nothing. */
    public suspend fun fetch(
        url: String,
        method: String = "GET",
        headers: Headers? = null,
        body: Body = Body.Empty,
        redirect: Redirect? = null,
        signal: AbortSignal? = null,
    ): Response = Response(
        awaitJs<JsResponse>(raw.fetch(url, requestInit(method, headers, body, redirect, null, signal, null))),
    )

    /** Opens a TCP connection to the target's `connect` handler. */
    public fun connect(hostname: String, port: Int, options: SocketOptions = SocketOptions()): Socket =
        Socket(raw.connect(jsObject("hostname" to hostname, "port" to port), options.toJs()))

    /**
     * The target's RPC methods, described by the external interface [T]. Every method returns a
     * `Promise`, whatever the target declares:
     *
     * ```
     * external interface Calculator {
     *     fun add(a: Int, b: Int): Promise<Int>
     * }
     *
     * env.service("CALCULATOR").rpc<Calculator>().add(1, 2).await()
     * ```
     */
    public fun <T : Any> rpc(): T = raw.unsafeCast<T>()
}

/** The Workers uploaded to a [Workers for Platforms](https://developers.cloudflare.com/cloudflare-for-platforms/workers-for-platforms/) namespace. */
public class DispatchNamespace internal constructor(private val raw: dynamic) {
    /** The Worker called [name]. Whether it exists only shows when it is called. */
    public fun get(name: String): Fetcher = Fetcher(raw.get(name))
}
