package com.santimattius.resilient.tracing

import com.santimattius.resilient.telemetry.ExecutionOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SignpostTraceBackendTest {
    @Test
    fun pairsOverlappingIntervalsAndLinksCompletedWork() {
        val sink = RecordingSink()
        val backend = SignpostTraceBackend(sink, maxActiveSpans = 2)
        val caller = backend.start(TraceKind.CALLER, null)
        val work = backend.start(TraceKind.SHARED_WORK, caller.reference)
        caller.end(ExecutionOutcome.CANCELLED)
        caller.end(ExecutionOutcome.FAILURE)
        work.end(ExecutionOutcome.SUCCESS)
        val nextCaller = backend.start(TraceKind.CALLER, caller.reference)
        nextCaller.link(work.reference)
        nextCaller.end(ExecutionOutcome.FAILURE)

        assertEquals(
            listOf(
                "begin CALLER 1 null",
                "begin SHARED_WORK 2 null",
                "end CALLER 1 CANCELLED",
                "end SHARED_WORK 2 SUCCESS",
                "begin CALLER 3 1",
                "link 3 2",
                "end CALLER 3 FAILURE",
            ),
            sink.events,
        )
    }

    @Test
    fun disabledAndOverflowSpansDoNotEmitOrConsumeCapacity() {
        val sink = RecordingSink().apply { enabled = false }
        val backend = SignpostTraceBackend(sink, maxActiveSpans = 1)
        val disabled = backend.start(TraceKind.CALLER, null)
        sink.enabled = true
        val active = backend.start(TraceKind.SHARED_WORK, disabled.reference)
        val overflow = backend.start(TraceKind.CALLER, active.reference)
        overflow.link(active.reference)
        overflow.end(ExecutionOutcome.SUCCESS)
        disabled.end(ExecutionOutcome.SUCCESS)
        active.end(ExecutionOutcome.SUCCESS)
        sink.rejectNext = true
        backend.start(TraceKind.CALLER, null).end(ExecutionOutcome.SUCCESS)
        val next = backend.start(TraceKind.CALLER, overflow.reference)
        next.end(ExecutionOutcome.SUCCESS)
        assertEquals(
            listOf("begin SHARED_WORK 1 null", "end SHARED_WORK 1 SUCCESS", "begin CALLER 2 null", "end CALLER 2 SUCCESS"),
            sink.events,
        )
        assertFailsWith<IllegalArgumentException> { SignpostTraceBackend(sink, maxActiveSpans = 0) }
    }

    @Test
    fun rejectsReferencesFromOtherBackends() {
        val sink = RecordingSink()
        val backend = SignpostTraceBackend(sink, maxActiveSpans = 2)
        val other = SignpostTraceBackend(RecordingSink(), maxActiveSpans = 1).start(TraceKind.SHARED_WORK, null)
        val caller = backend.start(TraceKind.CALLER, other.reference)
        caller.link(other.reference)
        caller.end(ExecutionOutcome.SUCCESS)
        other.end(ExecutionOutcome.SUCCESS)
        assertEquals(listOf("begin CALLER 1 null", "end CALLER 1 SUCCESS"), sink.events)
    }

    private class RecordingSink : SignpostSink {
        val events = mutableListOf<String>()
        var enabled = true
        var rejectNext = false
        private var next = 1uL

        override fun isEnabled() = enabled

        override fun begin(kind: TraceKind, parent: ULong?): ULong {
            if (rejectNext) {
                rejectNext = false
                return 0uL
            }
            return next++.also { events += "begin $kind $it $parent" }
        }

        override fun end(kind: TraceKind, id: ULong, outcome: ExecutionOutcome) {
            events += "end $kind $id $outcome"
        }

        override fun link(caller: ULong, work: ULong) {
            events += "link $caller $work"
        }
    }
}
