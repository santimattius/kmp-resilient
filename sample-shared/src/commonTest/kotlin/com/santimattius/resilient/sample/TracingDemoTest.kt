package com.santimattius.resilient.sample

import com.santimattius.resilient.telemetry.ExecutionOutcome
import com.santimattius.resilient.tracing.TraceBackend
import com.santimattius.resilient.tracing.TraceKind
import com.santimattius.resilient.tracing.TraceReference
import com.santimattius.resilient.tracing.TraceSpan
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TracingDemoTest {
    @Test
    fun twoCallersShareOneTracedExecution() = runTest {
        val backend = RecordingBackend()
        val result = runTracingDemo(backend)

        assertEquals(2, result.completedCalls)
        assertEquals(1, result.workExecutions)
        val work = backend.spans.single { it.kind == TraceKind.SHARED_WORK }
        assertNull(work.parent)
        assertEquals(listOf(ExecutionOutcome.SUCCESS), work.outcomes)
        val callers = backend.spans.filter { it.kind == TraceKind.CALLER }
        assertEquals(2, callers.size)
        callers.forEach { caller ->
            assertEquals(listOf(work.reference), caller.links)
            assertEquals(listOf(ExecutionOutcome.SUCCESS), caller.outcomes)
        }
    }

    @Test
    fun callerTraceStartFailureDoesNotStallSharedWork() = runTest {
        val recording = RecordingBackend()
        val failingBackend = object : TraceBackend {
            override fun start(kind: TraceKind, parent: TraceReference?): TraceSpan {
                check(kind != TraceKind.CALLER) { "Caller trace unavailable" }
                return recording.start(kind, parent)
            }
        }

        val result = runTracingDemo(failingBackend)

        assertEquals(2, result.completedCalls)
        assertEquals(1, result.workExecutions)
    }

    private class RecordingBackend : TraceBackend {
        val spans = mutableListOf<Span>()

        override fun start(kind: TraceKind, parent: TraceReference?): TraceSpan =
            Span(kind, parent).also(spans::add)
    }

    private class Span(val kind: TraceKind, val parent: TraceReference?) : TraceSpan {
        override val reference = object : TraceReference {}
        val links = mutableListOf<TraceReference>()
        val outcomes = mutableListOf<ExecutionOutcome>()
        override fun link(target: TraceReference) { links.add(target) }
        override fun end(outcome: ExecutionOutcome) { outcomes.add(outcome) }
    }
}
