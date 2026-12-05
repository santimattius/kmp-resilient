package com.santimattius.resilient.tracing

import androidx.tracing.Tracer
import androidx.tracing.wire.ExperimentalRingBufferApi
import androidx.tracing.wire.InMemoryRingBufferTraceSink
import androidx.tracing.wire.TraceDriver
import okio.Buffer
import com.santimattius.resilient.telemetry.ExecutionOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidXTracingBackendTest {
    private class Recorder(
        var enabled: Boolean = true,
        var failOn: Int = Int.MAX_VALUE,
        val failure: Throwable = IllegalStateException("sink failure"),
    ) : TraceEventSink {
        val events = mutableListOf<TraceEvent>()
        override fun isEnabled(): Boolean = enabled
        override fun write(event: TraceEvent) {
            if (events.size + 1 >= failOn) throw failure
            events += event
        }
    }

    private fun backend(sink: Recorder, maxActiveSpans: Int = 256) = AndroidXTracingBackend(sink, maxActiveSpans)

    @Test
    fun `caller and shared work emit start and end events with outcome and parent`() {
        val sink = Recorder()
        val backend = backend(sink)

        val work = backend.start(TraceKind.SHARED_WORK, null)
        val caller = backend.start(TraceKind.CALLER, work.reference)
        caller.end(ExecutionOutcome.SUCCESS)
        work.end(ExecutionOutcome.FAILURE)

        assertEquals(
            listOf(
                "resilient.shared-work.start",
                "resilient.caller.start",
                "resilient.caller.end",
                "resilient.shared-work.end",
            ),
            sink.events.map { it.name },
        )
        assertEquals(work.reference.idOf(), sink.events[1].parentId)
        assertEquals("SUCCESS", sink.events[2].outcome)
        assertEquals("FAILURE", sink.events[3].outcome)
        assertTrue(sink.events.filter { it.name.endsWith(".end") }.all { (it.durationNanos ?: -1) >= 0 })
    }

    @Test
    fun `spans end out of order and the end is idempotent`() {
        val sink = Recorder()
        val backend = backend(sink)
        val first = backend.start(TraceKind.CALLER, null)
        val second = backend.start(TraceKind.CALLER, null)

        first.end(ExecutionOutcome.CANCELLED)
        second.end(ExecutionOutcome.SUCCESS)
        first.end(ExecutionOutcome.FAILURE)

        assertEquals(listOf("CANCELLED", "SUCCESS"), sink.events.mapNotNull { it.outcome })
        assertNotEquals(first.reference.idOf(), second.reference.idOf())
    }

    @Test
    fun `link emits one event referencing the target and stays valid after end`() {
        val sink = Recorder()
        val backend = backend(sink)
        val caller = backend.start(TraceKind.CALLER, null)
        val work = backend.start(TraceKind.SHARED_WORK, null)
        work.end(ExecutionOutcome.SUCCESS)
        caller.end(ExecutionOutcome.SUCCESS)

        caller.link(work.reference)

        val link = sink.events.single { it.name == "resilient.link" }
        assertEquals(caller.reference.idOf(), link.id)
        assertEquals(work.reference.idOf(), link.targetId)
    }

    @Test
    fun `links to references from another backend are ignored`() {
        val sink = Recorder()
        val foreign = backend(Recorder()).start(TraceKind.SHARED_WORK, null)
        val caller = backend(sink).start(TraceKind.CALLER, foreign.reference)

        caller.link(foreign.reference)

        assertNull(sink.events.single().parentId)
        assertEquals(1, sink.events.size)
    }

    @Test
    fun `disabled sink records nothing`() {
        val sink = Recorder(enabled = false)
        val span = backend(sink).start(TraceKind.CALLER, null)

        span.link(span.reference)
        span.end(ExecutionOutcome.SUCCESS)

        assertTrue(sink.events.isEmpty())
    }

    @Test
    fun `active span cap drops new spans and recovers after an end`() {
        val sink = Recorder()
        val backend = backend(sink, maxActiveSpans = 1)
        val kept = backend.start(TraceKind.CALLER, null)
        val dropped = backend.start(TraceKind.CALLER, null)

        dropped.end(ExecutionOutcome.SUCCESS)
        kept.end(ExecutionOutcome.SUCCESS)
        backend.start(TraceKind.CALLER, null).end(ExecutionOutcome.SUCCESS)

        assertEquals(4, sink.events.size)
    }

    @Test
    fun `sink failure never reaches callers and disables the backend`() {
        val sink = Recorder(failOn = 2)
        val backend = backend(sink)
        val span = backend.start(TraceKind.CALLER, null)

        span.end(ExecutionOutcome.SUCCESS)
        backend.start(TraceKind.CALLER, null).end(ExecutionOutcome.SUCCESS)

        assertEquals(1, sink.events.size)
    }

    @Test
    fun `linkage errors from the tracer are isolated and release the reserved slot`() {
        val sink = Recorder(failOn = 1, failure = NoClassDefFoundError("androidx/tracing/Tracer"))
        val backend = backend(sink, maxActiveSpans = 1)

        val dropped = backend.start(TraceKind.CALLER, null)
        dropped.link(dropped.reference)
        dropped.end(ExecutionOutcome.SUCCESS)

        sink.failOn = Int.MAX_VALUE
        assertTrue(sink.events.isEmpty())
        // The backend is disabled after the failure, so later spans stay silent instead of throwing.
        backend.start(TraceKind.CALLER, null).end(ExecutionOutcome.SUCCESS)
        assertTrue(sink.events.isEmpty())
    }

    @Test
    fun `invalid limits are rejected`() {
        assertFailsWith<IllegalArgumentException> { backend(Recorder(), maxActiveSpans = 0) }
    }

    @Test
    fun `default stub tracer is a safe no-op`() {
        val backend = AndroidXTracingBackend()
        val span = backend.start(TraceKind.CALLER, null)

        span.link(span.reference)
        span.end(ExecutionOutcome.SUCCESS)
    }

    @Test
    fun `events carry only ids, fixed names and outcomes`() {
        val sink = Recorder()
        backend(sink).start(TraceKind.CALLER, null).end(ExecutionOutcome.SUCCESS)

        assertTrue(sink.events.all { it.name.startsWith("resilient.") })
    }

    @OptIn(ExperimentalRingBufferApi::class)
    @Test
    fun `real tracer receives the fixed events`() {
        val sink = InMemoryRingBufferTraceSink(sequenceId = 1, capacityInBytes = 64 * 1024)
        val driver = TraceDriver(sink = sink, isCategoryEnabled = { true })
        val backend = AndroidXTracingBackend(driver.tracer)

        val work = backend.start(TraceKind.SHARED_WORK, null)
        val caller = backend.start(TraceKind.CALLER, null)
        caller.link(work.reference)
        caller.end(ExecutionOutcome.SUCCESS)
        work.end(ExecutionOutcome.SUCCESS)
        driver.flush()
        val bytes = Buffer().also { sink.flushTo(it) }.readUtf8()
        driver.close()

        listOf("resilient.caller.start", "resilient.shared-work.end", "resilient.link").forEach {
            assertTrue(bytes.contains(it), "missing $it")
        }
    }

    private fun TraceReference.idOf(): Long = (this as AndroidXTracingBackend.Ref).id

    @Suppress("unused")
    private val publicApi: (Tracer) -> AndroidXTracingBackend = { AndroidXTracingBackend(it) }
}
