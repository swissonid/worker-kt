@file:JsModule("cloudflare:workers")

package dev.gwunderlabs.workerkt.runtime

/** The runtime's own base class. Extend [dev.gwunderlabs.workerkt.DurableObject] instead. */
@JsName("DurableObject")
public open external class JsDurableObject(ctx: Any, env: Any)

/** The runtime's own base class. Extend [dev.gwunderlabs.workerkt.WorkerEntrypoint] instead. */
@JsName("WorkerEntrypoint")
public open external class JsWorkerEntrypoint(ctx: Any, env: Any)

/** Extend this to pass an object by reference over RPC. Subclasses need [JsExport]. */
public open external class RpcTarget

internal external val tracing: dynamic
