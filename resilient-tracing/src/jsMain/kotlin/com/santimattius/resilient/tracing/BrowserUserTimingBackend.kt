package com.santimattius.resilient.tracing

import com.santimattius.resilient.telemetry.ExecutionOutcome
import kotlin.js.jsTypeOf

/**
 * Browser-window User Timing Level 3 adapter. No-op in Node, workers or unsupported environments.
 * Owns at most [maxRetainedEntries] completed measures/link marks and [maxActiveSpans] active spans.
 * New spans are dropped at capacity. Recording failures disable this instance; cleanup is best-effort.
 * Metadata contains only local IDs, fixed categories and outcomes, not operation data.
 * Use within one window realm; parent/link metadata does not imply native DevTools graph support.
 */
class BrowserUserTimingBackend internal constructor(
    private val timing: UserTiming?,
    private val maxRetainedEntries: Int,
    private val maxActiveSpans: Int,
) : TraceBackend {
    constructor(maxRetainedEntries: Int = 256, maxActiveSpans: Int = 256) :
        this(browserUserTiming(), maxRetainedEntries, maxActiveSpans)

    init {
        require(maxRetainedEntries > 0) { "maxRetainedEntries must be positive" }
        require(maxActiveSpans > 0) { "maxActiveSpans must be positive" }
    }

    private class Ref(val owner: Any, val id: String) : TraceReference
    private data class Entry(val name: String, val measure: Boolean)
    private val owner = Any()
    private val namespace = "resilient:${++backendSequence}:"
    private var sequence = 0L
    private var active = 0
    private var enabled = timing != null
    private val entries = ArrayDeque<Entry>()

    override fun start(kind: TraceKind, parent: TraceReference?): TraceSpan {
        if (!enabled || active >= maxActiveSpans) return Dropped
        var span: TraceSpan = Dropped
        safely {
            val started = timing!!.now()
            check(started.isFinite() && started >= 0)
            val category = when (kind) {
                TraceKind.CALLER -> "caller"
                TraceKind.SHARED_WORK -> "shared-work"
            }
            val parentId = if (kind == TraceKind.CALLER) owned(parent)?.id else null
            span = Span(Ref(owner, nextId()), category, parentId, started)
            active++
        }
        return span
    }

    private fun owned(reference: TraceReference?): Ref? = (reference as? Ref)?.takeIf { it.owner === owner }
    private fun nextId(): String = "$namespace${++sequence}"

    private inner class Span(
        override val reference: Ref,
        private val kind: String,
        private val parentId: String?,
        private val started: Double,
    ) : TraceSpan {
        private var ended = false

        override fun link(target: TraceReference) {
            if (ended) return
            val targetId = owned(target)?.id ?: return
            safely {
                record(Entry("${nextId()}:link", false)) {
                    timing!!.mark(it, TimingDetail(reference.id, targetId = targetId))
                }
            }
        }

        override fun end(outcome: ExecutionOutcome) {
            if (ended) return
            ended = true
            active--
            safely {
                val end = timing!!.now()
                check(end.isFinite() && end >= started)
                record(Entry("${reference.id}:$kind", true)) {
                    timing.measure(it, started, end, TimingDetail(reference.id, kind, parentId, outcome = outcome.name))
                }
            }
        }
    }

    private fun record(entry: Entry, write: (String) -> Unit) {
        if (entries.size == maxRetainedEntries) {
            val oldest = entries.first()
            timing!!.clear(oldest.name, oldest.measure)
            entries.removeFirst()
        }
        // Register before writing so a partially successful browser call is also cleaned up.
        entries.addLast(entry)
        write(entry.name)
    }

    private fun safely(block: () -> Unit) {
        if (!enabled) return
        try {
            block()
        } catch (_: Throwable) {
            enabled = false
            while (entries.isNotEmpty()) {
                val entry = entries.removeFirst()
                try {
                    timing!!.clear(entry.name, entry.measure)
                } catch (_: Throwable) {
                    // A broken browser API cannot guarantee removal; never continue adding entries.
                }
            }
        }
    }

    private object Dropped : TraceSpan, TraceReference {
        override val reference: TraceReference get() = this
        override fun link(target: TraceReference) = Unit
        override fun end(outcome: ExecutionOutcome) = Unit
    }
}

private var backendSequence = 0L

internal data class TimingDetail(
    val id: String,
    val kind: String? = null,
    val parentId: String? = null,
    val targetId: String? = null,
    val outcome: String? = null,
)

internal interface UserTiming {
    fun now(): Double
    fun measure(name: String, start: Double, end: Double, detail: TimingDetail)
    fun mark(name: String, detail: TimingDetail)
    fun clear(name: String, measure: Boolean)
}

private fun browserUserTiming(): UserTiming? = try {
    val performance: dynamic = js("typeof window === 'object' && window !== null ? window.performance : null")
    if (performance != null && listOf("now", "measure", "mark", "clearMeasures", "clearMarks").all {
            jsTypeOf(performance[it]) == "function"
        }
    ) BrowserTiming(performance) else null
} catch (_: Throwable) {
    null
}

private class BrowserTiming(private val performance: dynamic) : UserTiming {
    override fun now(): Double = performance.now() as Double

    override fun measure(name: String, start: Double, end: Double, detail: TimingDetail) {
        val options = js("({})")
        options.start = start
        options.end = end
        options.detail = detail.toJs()
        val entry = performance.measure(name, options)
        // Old APIs may ignore options instead of rejecting them. Do not silently lose correlations.
        check(entry != null && entry.detail != null && entry.detail.id == detail.id)
    }

    override fun mark(name: String, detail: TimingDetail) {
        val options = js("({})")
        options.detail = detail.toJs()
        val entry = performance.mark(name, options)
        check(entry != null && entry.detail != null && entry.detail.id == detail.id)
    }

    override fun clear(name: String, measure: Boolean) {
        if (measure) performance.clearMeasures(name) else performance.clearMarks(name)
    }

    private fun TimingDetail.toJs(): dynamic {
        val value = js("({})")
        value.id = id
        if (kind != null) value.kind = kind
        if (parentId != null) value.parentId = parentId
        if (targetId != null) value.targetId = targetId
        if (outcome != null) value.outcome = outcome
        return value
    }
}
