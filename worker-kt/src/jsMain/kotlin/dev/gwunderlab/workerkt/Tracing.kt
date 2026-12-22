package dev.gwunderlab.workerkt

import dev.gwunderlab.workerkt.runtime.tracing
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.asPromise
import kotlinx.coroutines.coroutineScope

/**
 * Runs [block] inside a new [trace span](https://developers.cloudflare.com/workers/observability/traces/).
 *
 * Spans opened meanwhile, including the runtime's own for `fetch`, KV and D1, are nested under it, also
 * with several running concurrently. It ends when [block] returns or throws. Nothing is recorded
 * unless tracing is enabled in the wrangler configuration.
 */
public suspend fun <T> withSpan(name: String, block: suspend (Span) -> T): T =
    activate(block) { run -> tracing.enterSpan(name, run) }

/** Like [withSpan], for code that does not suspend. */
public fun <T> withSpanSync(name: String, block: (Span) -> T): T =
    tracing.enterSpan(name) { span: dynamic -> block(Span(span)) }.unsafeCast<T>()

/** Creates a span without making it active. End it with [Span.end]. */
public fun startSpan(name: String): Span = Span(tracing.startSpan(name))

/** The span that new ones would be nested under, or null. */
public fun activeSpan(): Span? {
    val span = tracing.getActiveSpan()
    return if (span == null) null else Span(span)
}

public class Span internal constructor(private val raw: dynamic) {
    /** Whether the span is being recorded. */
    public val isTraced: Boolean get() = raw.isTraced.unsafeCast<Boolean>()

    public val context: SpanContext
        get() {
            val context = raw.spanContext()
            return SpanContext(
                context.traceId.unsafeCast<String>(), context.spanId.unsafeCast<String>(), context.traceFlags.unsafeCast<Int>(),
            )
        }

    public fun setAttribute(key: String, value: String): Span = apply { raw.setAttribute(key, value) }
    public fun setAttribute(key: String, value: Boolean): Span = apply { raw.setAttribute(key, value) }
    public fun setAttribute(key: String, value: Number): Span = apply { raw.setAttribute(key, value.toDouble()) }

    public fun recordException(exception: Throwable) {
        val name = exception::class.simpleName ?: "Error"
        raw.recordException(
            jsObject("name" to name, "message" to exception.message.orEmpty(), "stack" to exception.asDynamic().stack),
        )
    }

    public fun setStatus(status: SpanStatus): Span = apply {
        raw.setStatus(
            when (status) {
                SpanStatus.Unset -> jsObject("code" to "unset")
                SpanStatus.Ok -> jsObject("code" to "ok")
                is SpanStatus.Error -> jsObject("code" to "error", "message" to status.message)
            },
        )
    }

    public fun updateName(name: String): Span = apply { raw.updateName(name) }
    public fun end() { raw.end() }

    /** Runs [block] with this span active, without ending it afterwards. */
    public suspend fun <T> use(block: suspend (Span) -> T): T =
        activate(block) { run -> tracing.withActiveSpan(raw) { run(raw) } }

    override fun equals(other: Any?): Boolean = other is Span && raw === other.raw
    override fun hashCode(): Int = raw.unsafeCast<Any>().hashCode()
}

public data class SpanContext(val traceId: String, val spanId: String, val traceFlags: Int)

public sealed interface SpanStatus {
    public data object Unset : SpanStatus
    public data object Ok : SpanStatus
    public data class Error(val message: String? = null) : SpanStatus
}

/**
 * The runtime tracks the active span through promises: whatever a callback awaits continues in the
 * span the callback was called in. So the coroutine has to start inside of the callback, undispatched.
 */
private suspend fun <T> activate(block: suspend (Span) -> T, enter: ((dynamic) -> dynamic) -> dynamic): T =
    coroutineScope {
        awaitJs(enter { span -> async(start = CoroutineStart.UNDISPATCHED) { block(Span(span)) }.asPromise() })
    }
