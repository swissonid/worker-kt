# worker-kt

Write [Cloudflare Workers](https://developers.cloudflare.com/workers/) in Kotlin. The goal is what
[workers-rs](https://github.com/cloudflare/workers-rs) offers for Rust. Kotlin is compiled to JavaScript,
not to WebAssembly.

```kotlin
@JsExport.Default
fun app() = routes {
    get("/books/:id") {
        val book = env.d1("DB")
            .prepare("SELECT * FROM books WHERE id = ?", param("id"))
            .first<Book>() ?: throw HttpException(404, "Book not found")
        Response.json(book)
    }
}
```

> **Status: early.** Nothing is published to a Maven repository yet and APIs may still change. The tests
> run in workerd, the open source Workers runtime. Nothing has been deployed to Cloudflare yet.

| Directory | |
| --- | --- |
| `gradle-plugin` | The plugin `dev.gwunderlab.workerkt`. Sets up Kotlin/JS and adds the task `buildWorker`. |
| `worker-kt` | The library: handlers, routing and bindings. |
| `worker-ktor` | Runs [Ktor](https://ktor.io) applications in a Worker. Optional. |
| `examples/d1-rest` | A REST API backed by D1. |
| `examples/ktor` | JSON, authentication, streaming and WebSockets with Ktor. |
| `integration-test` | A Worker that tests the bindings. |

## Run an example

Needs a JDK (17 or later) and Node.js.

```sh
cd examples/d1-rest
npm install
npm run dev     # rebuilds on change
npm test
```

## Start a project

Until there is a release, publish to your local Maven repository first:

```sh
./gradlew publishToMavenLocal
./gradlew -p gradle-plugin publishToMavenLocal
```

`settings.gradle.kts`:

```kotlin
pluginManagement { repositories { mavenLocal(); gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement { repositories { mavenLocal(); mavenCentral() } }
```

`build.gradle.kts`:

```kotlin
plugins { id("dev.gwunderlab.workerkt") version "0.1.0-SNAPSHOT" }
```

`wrangler.jsonc`:

```jsonc
{
  "name": "hello",
  "main": "build/worker/index.mjs",
  "compatibility_date": "2026-12-17",
  "build": { "command": "./gradlew -q buildWorker", "watch_dir": "src" }
}
```

The code goes to `src/jsMain/kotlin`.

## More than HTTP

```kotlin
@JsExport.Default
fun app() = worker {
    routes { get("/") { Response.text("Hello") } }
    scheduled { event, env, ctx -> println(event.cron) }
    queue<Order> { batch, env, ctx -> batch.messages.forEach { println(it.body) } }
}

@JsExport
class Counter(ctx: DurableObjectState, env: Env) : DurableObject(ctx, env) {
    override suspend fun fetch(request: Request): Response {
        val count = (ctx.storage.get<Int>("count") ?: 0) + 1
        ctx.storage.put("count", count)
        return Response.text("$count")
    }
}
```

With Ktor, using `dev.gwunderlab.workerkt:worker-ktor`:

```kotlin
@JsExport.Default
fun app() = ktor {
    routing { get("/") { call.respondText("Hello from Ktor") } }
}
```

## Compared with workers-rs

| | worker-kt |
| --- | --- |
| Handlers: fetch, scheduled, queue, email, TCP, UDP | Tested. Forwarding, replying to and rejecting emails is untested. |
| Router, CORS, forms, streams, cache, WebSockets, fetch | Tested |
| D1, KV, R2, Queues | Tested |
| Durable Objects: storage, SQL, alarms, transactions, hibernation, RPC | Tested |
| Service bindings, RPC, static assets | Tested |
| Rate limiting, Secrets Store, sending email, version metadata, Analytics Engine | Tested with local simulations |
| Tracing spans | The calls are tested, the recorded traces are not |
| Workers AI, dispatch namespaces | Tested only against stand-ins, as they exist only remotely |
| Hyperdrive | Credentials tested, `connect()` untested |
| TCP sockets | Tested, except for `startTls()` and `handleAsNodeConnection()` |
| Containers | Untested |
| `signal`, panic handling, Emscripten, wasm source maps | Not applicable, as they are about WebAssembly |
| `http` and axum integration | Ktor takes that place |
| Project templates | Missing |
