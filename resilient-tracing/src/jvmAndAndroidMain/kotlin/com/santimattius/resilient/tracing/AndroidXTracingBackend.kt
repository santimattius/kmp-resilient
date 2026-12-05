package com.santimattius.resilient.tracing

import androidx.tracing.Tracer
import com.santimattius.resilient.telemetry.ExecutionOutcome
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * AndroidX Tracing adapter for Android and desktop JVM. The application owns the [tracer] (for example
 * `TraceDriver(...).tracer`); this class never installs a global tracer. The default stub tracer is a no-op.
 *
 * AndroidX Tracing 2.0 sections are bound to one thread and cannot end out of order, while caller and
 * shared-work spans cross threads. Spans are therefore written as zero-duration events: `resilient.<kind>.start`,
 * `resilient.<kind>.end` (with the outcome and wall-clock duration) and `resilient.link`. They are correlated by
 * local numeric IDs, so Perfetto shows marks and not duration bars.
 *
 * At most [maxActiveSpans] spans are active; new ones are dropped at capacity. Events contain only local IDs,
 * fixed names, outcomes and durations, never operation data. A tracer failure is isolated from callers and
 * disables this instance, including linkage errors from a mismatched AndroidX version.
 */
class AndroidXTracingBackend internal constructor(
    private val sink: TraceEventSink,
    private val maxActiveSpans: Int,
) : TraceBackend {
    constructor(tracer: Tracer = Tracer.getStubTracer(), maxActiveSpans: Int = 256) :
        this(TracerEventSink(tracer), maxActiveSpans)

    init {
        require(maxActiveSpans > 0) { "maxActiveSpans must be positive" }
    }

    internal class Ref(val owner: Any, val id: Long) : TraceReference

    private val owner = Any()
    private val sequence = AtomicLong()
    private val active = AtomicInteger()
    private val enabled = AtomicBoolean(true)

    override fun start(kind: TraceKind, parent: TraceReference?): TraceSpan {
        if (!enabled.get() || !reserve()) return Dropped
        val span = Span(Ref(owner, sequence.incrementAndGet()), kind.eventName(), System.nanoTime())
        val parentId = if (kind == TraceKind.CALLER) (parent as? Ref)?.takeIf { it.owner === owner }?.id else null
        if (!safely { if (sink.isEnabled()) sink.write(TraceEvent("resilient.${span.kind}.start", span.reference.id, parentId)) }) {
            active.decrementAndGet()
            return Dropped
        }
        return span
    }

    private fun reserve(): Boolean {
        while (true) {
            val current = active.get()
            if (current >= maxActiveSpans) return false
            if (active.compareAndSet(current, current + 1)) return true
        }
    }

    private fun TraceKind.eventName() = when (this) {
        TraceKind.CALLER -> "caller"
        TraceKind.SHARED_WORK -> "shared-work"
    }

    private inner class Span(
        override val reference: Ref,
        val kind: String,
        private val startedNanos: Long,
    ) : TraceSpan {
        private val ended = AtomicBoolean(false)

        override fun link(target: TraceReference) {
            val targetId = (target as? Ref)?.takeIf { it.owner === owner }?.id ?: return
            safely { if (sink.isEnabled()) sink.write(TraceEvent("resilient.link", reference.id, targetId = targetId)) }
        }

        override fun end(outcome: ExecutionOutcome) {
            if (!ended.compareAndSet(false, true)) return
            active.decrementAndGet()
            val duration = System.nanoTime() - startedNanos
            safely {
                if (sink.isEnabled()) {
                    sink.write(TraceEvent("resilient.$kind.end", reference.id, outcome = outcome.name, durationNanos = duration))
                }
            }
        }
    }

    private fun safely(block: () -> Unit): Boolean {
        if (!enabled.get()) return false
        return try {
            block()
            true
        } catch (error: VirtualMachineError) {
            throw error
        } catch (_: Throwable) {
            // Includes linkage errors from a mismatched androidx.tracing at runtime; never reach the caller.
            enabled.set(false)
            false
        }
    }

    private object Dropped : TraceSpan, TraceReference {
        override val reference: TraceReference get() = this
        override fun link(target: TraceReference) = Unit
        override fun end(outcome: ExecutionOutcome) = Unit
    }
}

internal data class TraceEvent(
    val name: String,
    val id: Long,
    val parentId: Long? = null,
    val targetId: Long? = null,
    val outcome: String? = null,
    val durationNanos: Long? = null,
)

internal interface TraceEventSink {
    fun isEnabled(): Boolean
    fun write(event: TraceEvent)
}

private const val CATEGORY = "resilient"

private class TracerEventSink(private val tracer: Tracer) : TraceEventSink {
    override fun isEnabled(): Boolean = tracer.isCategoryEnabled(CATEGORY)

    override fun write(event: TraceEvent) {
        tracer.instant(category = CATEGORY, name = event.name) {
            addMetadataEntry("span.id", event.id)
            event.parentId?.let { addMetadataEntry("parent.id", it) }
            event.targetId?.let { addMetadataEntry("link.id", it) }
            event.outcome?.let { addMetadataEntry("outcome", it) }
            event.durationNanos?.let { addMetadataEntry("duration.ns", it) }
            addCorrelationId(event.id)
        }
    }
}
