# PetClinic

[Spring PetClinic](https://github.com/spring-projects/spring-petclinic), the sample application of Spring Boot,
as a Cloudflare Worker: Ktor instead of Spring MVC, [Koin](https://insert-koin.io) for dependency injection,
Ktor's HTML DSL instead of Thymeleaf, and D1 instead of H2.

The same code also runs as an ordinary Ktor server on the JVM. See [below](#one-application-two-platforms).

It has the same pages, addresses and sample data. Differences: missing owners and pets answer with 404 instead of
500, invalid forms with 422 instead of 200, and there are no translations.

```sh
npm install
npm run dev       # as a Worker
npm run dev:jvm   # as a server on the JVM
npm test          # the same tests against both
```

To deploy it, which also creates the database:

```sh
npx wrangler deploy
npx wrangler d1 migrations apply DB --remote
```

There is no login, as in the original, so everyone who knows the address can change the data.

## One application, two platforms

Routes, pages, forms, validation and SQL are in `commonMain`. A platform only adds its start function and an
implementation of the interface `Database`, which Koin passes on to the repositories.

`src/jsMain`, the Worker with D1:

```kotlin
@JsExport.Default
fun app() = ktor {
    petClinic(module { single<Database> { D1(env.d1("DB")) } })
}
```

`src/jvmMain`, the server with SQLite, set up with the same migration:

```kotlin
fun main() {
    embeddedServer(Netty, port = System.getenv("PORT")?.toInt() ?: 8080) {
        petClinic(module { single<Database> { Sqlite() } })
        routing { staticResources("/", "public") }
    }.start(wait = true)
}
```

This works as long as the shared code only uses libraries that support both Kotlin/JS and the JVM, as Ktor, Koin,
kotlinx.html and kotlinx.serialization do.

## Measurements

Measured on Cloudflare on 22 December 2026, from one computer in Switzerland. The Worker ran in Zurich, the
database in Eastern Europe. Times are as seen by the client, so they include the network. A static file, which
does not run the Worker, took 11 ms.

One request at a time, 50 per page:

| Page | Median | 95 % faster than |
| --- | --- | --- |
| Welcome, without the database | 11 ms | 15 ms |
| Vets as JSON, cached in memory | 11 ms | 36 ms |
| List of owners, 2 queries | 24 ms | 30 ms |
| Owner with pets and visits, 3 queries | 24 ms | 29 ms |
| Form of a pet, 4 queries | 25 ms | 30 ms |

Pages with database queries, at a fixed rate for 12 seconds each:

| Requests per second | Median | 95 % faster than | Refused |
| --- | --- | --- | --- |
| 100 | 24 ms | 37 ms | 0 |
| 200 | 24 ms | 34 ms | 0 |
| 300 | 25 ms | 40 ms | 0 |
| 400 | 25 ms | 43 ms | 0 |
| 500 | 28 ms | 52 ms | 0 |
| 600 | 27 ms | 58 ms | 24 % |

These numbers are from before Koin was added. Repeated with Koin, the times up to 400 requests per second were the
same within 4 ms, but D1 already refused 11 % at 500 per second. So expect the limit between 400 and 600.

The limit is the database, not the Worker: one D1 database runs its queries one after another. The application
answers with 503 when D1 refuses a query.

- CPU time per request: 2 ms in the median, for pages with queries.
- First request to a new instance: 120 to 210 ms, in 8 attempts.
- Size of the Worker: 2.6 MiB, or 438 KiB compressed, of which Koin is 36 KiB compressed.
