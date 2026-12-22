@file:JsModule("cloudflare:sockets")

package dev.gwunderlabs.workerkt.runtime

@JsName("connect")
internal external fun jsConnect(address: dynamic, options: dynamic): dynamic
