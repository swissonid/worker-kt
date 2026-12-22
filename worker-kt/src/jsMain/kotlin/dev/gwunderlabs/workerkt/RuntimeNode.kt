@file:JsModule("cloudflare:node")

package dev.gwunderlabs.workerkt.runtime

@JsName("handleAsNodeConnection")
internal external fun jsHandleAsNodeConnection(socket: dynamic): dynamic
