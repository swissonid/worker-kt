@file:JsModule("cloudflare:node")

package dev.gwunderlab.workerkt.runtime

@JsName("handleAsNodeConnection")
internal external fun jsHandleAsNodeConnection(socket: dynamic): dynamic
