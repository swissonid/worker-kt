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
> run in workerd, the open source Workers runtime. In December 2026 they were also run once on
> Cloudflare itself, except for the features marked with 💰 below.

| Directory | |
| --- | --- |
| `gradle-plugin` | The plugin `dev.gwunderlabs.workerkt`. Sets up Kotlin/JS and adds the task `buildWorker`. |
| `worker-kt` | The library: handlers, routing and bindings. |
| `worker-ktor` | Runs [Ktor](https://ktor.io) applications in a Worker. Optional. |
| `examples/d1-rest` | A REST API backed by D1. |
| `examples/ktor` | JSON, authentication, streaming and WebSockets with Ktor. |
| `examples/petclinic` | [Spring PetClinic](https://github.com/spring-projects/spring-petclinic) with Ktor, Koin and D1. The same code also [runs on the JVM](examples/petclinic). |
| `integration-test` | A Worker that tests the bindings. |
| `parity-test` | Runs the integration tests of workers-rs against a Kotlin port of their Worker. |
| `templates/hello-world` | A project to start from. |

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

Then copy [`templates/hello-world`](templates/hello-world) and run:

```sh
npm install
npm run dev
```

The code is in `src/jsMain/kotlin`. `build.gradle.kts` only needs the plugin, which adds the library:

```kotlin
plugins { id("dev.gwunderlabs.workerkt") version "0.1.0-SNAPSHOT" }
```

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

With Ktor, using `dev.gwunderlabs.workerkt:worker-ktor`:

```kotlin
@JsExport.Default
fun app() = ktor {
    routing { get("/") { call.respondText("Hello from Ktor") } }
}
```

## Compared with workers-rs

| | worker-kt |
| --- | --- |
| Handlers: fetch, scheduled, queue | Tested |
| Handlers: email, TCP, UDP | 💰 Tested locally |
| Router, CORS, forms, streams, cache, WebSockets, fetch | Tested |
| D1, KV, R2, Queues | Tested |
| Durable Objects: storage, SQL, alarms, transactions, hibernation, RPC | Tested |
| Service bindings, RPC, static assets | Tested |
| Rate limiting, Secrets Store, version metadata, Analytics Engine | Tested |
| Sending email | 💰 Tested with a local simulation |
| Tracing spans | Tested. The recorded traces were checked on Cloudflare. |
| Workers AI | Tested with a stand-in locally, and with real models on Cloudflare |
| Dispatch namespaces | 💰 Tested only with a stand-in |
| Hyperdrive | 💰 Credentials and `connect()` tested locally, not with a database |
| TCP sockets, TLS, `node:net` servers | Tested |
| Containers | Tested, on Cloudflare with the scheduling policy `durable_object` |
| `signal`, panic handling, Emscripten, wasm source maps | Not applicable, as they are about WebAssembly |
| `http` and axum integration | Ktor takes that place |
| Project templates | One, `templates/hello-world` |

### 💰 Needs more money or setup

These features are implemented, but not tested on Cloudflare, because that takes more than a basic account:

| | Needed for a test on Cloudflare |
| --- | --- |
| Dispatch namespaces | Workers for Platforms, a paid add-on |
| TCP and UDP from the internet | A domain on a paid plan (Pro or higher) |
| Receiving and sending email | A domain set up for email, and an API token that may use it |
| Hyperdrive | A database reachable from the internet, and an API token that may use Hyperdrive |

### Tested with the suite of workers-rs

`parity-test/run.sh` downloads the integration tests of workers-rs at a fixed commit and runs them,
unmodified, against a Kotlin port of the Worker they are written for. Of 174 tests, 172 pass and 2 are
disabled by their authors. The two container tests need Docker and only run if `TEST_CONTAINER_NAME` is set.
The script adds one test of our own, on how containers end.

Two of its 27 files are left out, because they are about WebAssembly: `panic.spec.ts` and `signal.spec.ts`.

The tests only see the answers of the Worker, so some of them prove less than for Rust:

- Checks inside the Worker are ported by hand. Those on how Rust converts `Option` values to JavaScript became
  checks on how `null` is converted to JSON.
- Where a test expects the debug output of a Rust type, the port formats its values that way.
- The port waits for the container with a request to `/echo` instead of `/ping`, to avoid
  [a bug in workerd](https://github.com/cloudflare/workerd/issues/7597).
- Rust closes a socket that goes out of scope. The port calls `use { }`, as Kotlin has nothing like it.

## Releasing

Start the workflow "Release" on GitHub with a version. It runs all tests and builds the packages. With `publish`
ticked it also signs and uploads them to Maven Central, as two deployments: the libraries and the Gradle plugin.
Both only become public once they are confirmed on [central.sonatype.com](https://central.sonatype.com/publishing).

It needs the repository secrets `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`, `SIGNING_KEY` and
`SIGNING_KEY_PASSWORD`.

## License

Copyright 2026 worker-kt contributors. Licensed under the [Apache License 2.0](LICENSE), like workers-rs.

The Worker in `parity-test` is a port of the test Worker of
[workers-rs](https://github.com/cloudflare/workers-rs), which is also licensed under Apache-2.0.
The schema and sample data of `examples/petclinic` come from
[Spring PetClinic](https://github.com/spring-projects/spring-petclinic), licensed under Apache-2.0 as well.
