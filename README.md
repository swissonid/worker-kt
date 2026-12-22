# worker-kt

Write [Cloudflare Workers](https://developers.cloudflare.com/workers/) in Kotlin. The goal is what
[workers-rs](https://github.com/cloudflare/workers-rs) offers for Rust. Kotlin is compiled to JavaScript,
not to WebAssembly.

```kotlin
@JsExport.Default
fun app() = routes {
    get("/hello/:name") { Response.text("Hello, ${param("name")}!") }
}
```

> **Status: early work in progress.** Nothing is published to a Maven repository yet, APIs still change,
> and not every binding has been verified. Nothing has been deployed to Cloudflare yet, only run locally
> in workerd.

## Layout

| Directory | |
| --- | --- |
| `gradle-plugin` | The Gradle plugin `dev.gwunderlab.workerkt`. It sets up Kotlin/JS and adds the task `buildWorker`. |
| `worker-kt` | The library: routing, HTTP, and the bindings (D1, KV, R2, Queues, Durable Objects and others). |
| `examples/d1-rest` | A REST API backed by D1. |
| `integration-test` | A Worker that exercises the bindings in workerd. |

A Ktor engine, `worker-ktor`, is planned.

## Running the example

Needs a JDK (17 or later) and Node.js.

```sh
cd examples/d1-rest
npm install
npm run dev     # applies migrations to a local D1 database, rebuilds on change
```

`npm test` runs its tests, also in `integration-test`.
