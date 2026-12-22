import dev.gwunderlabs.workerkt.d1
import dev.gwunderlabs.workerkt.ktor.env
import dev.gwunderlabs.workerkt.ktor.ktor
import org.koin.dsl.module

/** PetClinic as a Cloudflare Worker, with D1. */
@JsExport.Default
fun app() = ktor {
    petClinic(module { single<Database> { D1(env.d1("DB")) } })
}
