package dev.gwunderlabs.workerkt

import kotlinx.serialization.serializer

/** The bindings of the wrangler configuration. Looking up one that is not configured throws. */
public external interface Env

/** The binding called [name] as the runtime provides it, for products this library has no wrapper for. */
public fun Env.binding(name: String): dynamic {
    val binding = asDynamic()[name]
    check(binding != null) { "Binding '$name' is not configured for this Worker." }
    return binding
}

/** The variable or secret called [name]. */
public fun Env.variable(name: String): String =
    binding(name).unsafeCast<Any>() as? String ?: error("Binding '$name' is not a string.")

/** The variable called [name], for variables that are objects in the wrangler configuration. */
public inline fun <reified T> Env.objectVariable(name: String): T = decodeJs(serializer<T>(), binding(name))

public fun Env.ai(name: String): Ai = Ai(binding(name))
public fun Env.analyticsEngine(name: String): AnalyticsEngineDataset = AnalyticsEngineDataset(binding(name))
/** The Worker's static assets. */
public fun Env.assets(name: String): Fetcher = Fetcher(binding(name))
public fun Env.d1(name: String): D1Database = D1Database(binding(name))
public fun Env.dispatchNamespace(name: String): DispatchNamespace = DispatchNamespace(binding(name))
public fun Env.durableObject(name: String): DurableObjectNamespace = DurableObjectNamespace(binding(name))
public fun Env.hyperdrive(name: String): Hyperdrive = Hyperdrive(binding(name))
public fun Env.kv(name: String): KvNamespace = KvNamespace(binding(name))
public fun Env.queue(name: String): Queue = Queue(binding(name))
public fun Env.r2(name: String): R2Bucket = R2Bucket(binding(name))
public fun Env.rateLimiter(name: String): RateLimiter = RateLimiter(binding(name))
public fun Env.secretsStore(name: String): SecretsStoreSecret = SecretsStoreSecret(binding(name))
public fun Env.sendEmail(name: String): EmailSender = EmailSender(binding(name))
/** Another Worker. */
public fun Env.service(name: String): Fetcher = Fetcher(binding(name))
public fun Env.versionMetadata(name: String): VersionMetadata =
    decodeJs(VersionMetadata.serializer(), binding(name))
