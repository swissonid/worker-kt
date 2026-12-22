@file:JsModule("node:net")

external fun createServer(onConnection: (dynamic) -> Unit): dynamic
