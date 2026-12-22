// On a file, @JsModule imports by name. On a declaration, it would import the module's default export.
@file:JsModule("cloudflare:email")

package dev.gwunderlab.workerkt.runtime

@JsName("EmailMessage")
internal external class JsEmailMessage(from: String, to: String, raw: String)
