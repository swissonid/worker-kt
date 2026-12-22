@file:JsModule("cloudflare:sockets")

package dev.gwunderlab.workerkt.runtime

@JsName("connect")
internal external fun jsConnect(address: dynamic, options: dynamic): dynamic
