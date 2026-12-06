package com.santimattius.resilient.tracing

import com.santimattius.resilient.telemetry.ExecutionOutcome
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

internal interface SignpostSink {
    fun isEnabled(): Boolean
    fun begin(kind: TraceKind, parent: ULong?): ULong
    fun end(kind: TraceKind, id: ULong, outcome: ExecutionOutcome)
    fun link(caller: ULong, work: ULong)
}

internal expect fun signpostSink(): SignpostSink

/** Records bounded caller and shared-work intervals in Apple Instruments. */
@OptIn(ExperimentalAtomicApi::class)
class SignpostTraceBackend internal constructor(
    private val sink: SignpostSink,
    private val maxActiveSpans: Int = 256,
) : TraceBackend {
    constructor(maxActiveSpans: Int = 256) : this(signpostSink(), maxActiveSpans)

    init {
        require(maxActiveSpans > 0) { "maxActiveSpans must be positive" }
    }

    private val active = AtomicInt(0)

    override fun start(kind: TraceKind, parent: TraceReference?): TraceSpan {
        if (!sink.isEnabled()) return Dropped
        while (true) {
            val count = active.load()
            if (count >= maxActiveSpans) return Dropped
            if (active.compareAndSet(count, count + 1)) break
        }
        try {
            val parentId = (parent as? Reference)?.takeIf { it.owner === this && kind == TraceKind.CALLER }?.id
            val id = sink.begin(kind, parentId)
            if (id == 0uL) {
                active.fetchAndAdd(-1)
                return Dropped
            }
            return Span(Reference(this, kind, id))
        } catch (error: Throwable) {
            active.fetchAndAdd(-1)
            throw error
        }
    }

    private class Reference(val owner: SignpostTraceBackend, val kind: TraceKind, val id: ULong) : TraceReference

    private inner class Span(override val reference: Reference) : TraceSpan {
        private val ended = AtomicBoolean(false)

        override fun link(target: TraceReference) {
            val work = target as? Reference ?: return
            if (reference.kind == TraceKind.CALLER && work.owner === this@SignpostTraceBackend && work.kind == TraceKind.SHARED_WORK) {
                sink.link(reference.id, work.id)
            }
        }

        override fun end(outcome: ExecutionOutcome) {
            if (!ended.compareAndSet(false, true)) return
            try {
                sink.end(reference.kind, reference.id, outcome)
            } finally {
                active.fetchAndAdd(-1)
            }
        }
    }

    private object Dropped : TraceSpan, TraceReference {
        override val reference: TraceReference get() = this
        override fun link(target: TraceReference) = Unit
        override fun end(outcome: ExecutionOutcome) = Unit
    }
}
