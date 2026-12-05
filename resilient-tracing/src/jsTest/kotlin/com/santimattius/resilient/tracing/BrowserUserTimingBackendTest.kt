package com.santimattius.resilient.tracing

import com.santimattius.resilient.annotations.ResilientExperimentalApi
import com.santimattius.resilient.composition.ResilientScope
import com.santimattius.resilient.composition.resilient
import com.santimattius.resilient.telemetry.ExecutionOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ResilientExperimentalApi::class, ExperimentalCoroutinesApi::class)
class BrowserUserTimingBackendTest {
    private data class Entry(val name: String, val start: Double?, val end: Double?, val detail: TimingDetail)

    private class Timing : UserTiming {
        var time = 0.0
        var failure: String? = null
        val recorded = mutableListOf<Entry>()
        val retained = mutableMapOf("foreign" to false)
        val cleared = mutableListOf<String>()
        override fun now(): Double {
            check(failure != "clock")
            return time
        }
        override fun measure(name: String, start: Double, end: Double, detail: TimingDetail) {
            retained[name] = true
            check(failure != "measure")
            recorded += Entry(name, start, end, detail)
        }
        override fun mark(name: String, detail: TimingDetail) {
            retained[name] = false
            check(failure != "mark")
            recorded += Entry(name, null, null, detail)
        }
        override fun clear(name: String, measure: Boolean) {
            cleared += name
            check(failure != "clear")
            assertEquals(measure, retained[name])
            retained.remove(name)
        }
    }

    @Test
    fun overlappingSpansKeepIndependentTimesParentsAndOutcomes() {
        val timing = Timing()
        val backend = BrowserUserTimingBackend(timing, 10, 10)
        val outer = backend.start(TraceKind.CALLER, null)
        timing.time = 2.0
        val inner = backend.start(TraceKind.CALLER, outer.reference)
        timing.time = 3.0
        outer.end(ExecutionOutcome.FAILURE)
        timing.time = 5.0
        inner.end(ExecutionOutcome.CANCELLED)
        inner.end(ExecutionOutcome.SUCCESS)
        assertEquals(listOf(0.0, 2.0), timing.recorded.map { it.start })
        assertEquals(listOf(3.0, 5.0), timing.recorded.map { it.end })
        assertEquals(listOf("FAILURE", "CANCELLED"), timing.recorded.map { it.detail.outcome })
        assertEquals(listOf("caller", "caller"), timing.recorded.map { it.detail.kind })
        assertNull(timing.recorded[0].detail.parentId)
        assertEquals(timing.recorded[0].detail.id, timing.recorded[1].detail.parentId)
    }

    @Test
    fun lateLinksSurviveWorkCompletionAndEntryEviction() {
        val timing = Timing()
        val backend = BrowserUserTimingBackend(timing, 1, 10)
        val work = backend.start(TraceKind.SHARED_WORK, null)
        work.end(ExecutionOutcome.SUCCESS)
        val workId = timing.recorded.single().detail.id
        assertEquals("shared-work", timing.recorded.single().detail.kind)
        val caller = backend.start(TraceKind.CALLER, null)
        caller.link(work.reference)
        val link = timing.recorded.last()
        assertEquals(workId, link.detail.targetId)
        caller.end(ExecutionOutcome.SUCCESS)
        assertEquals(link.detail.id, timing.recorded.last().detail.id)
        assertEquals("SUCCESS", timing.recorded.last().detail.outcome)
        assertEquals(2, timing.retained.size) // One own entry and one foreign entry.
        assertTrue("foreign" in timing.retained)
        assertFalse("foreign" in timing.cleared)
    }

    @Test
    fun backendInstancesDoNotShareNamesParentsOrLinks() {
        val timing = Timing()
        val a = BrowserUserTimingBackend(timing, 5, 5)
        val b = BrowserUserTimingBackend(timing, 5, 5)
        val parent = a.start(TraceKind.CALLER, null)
        val child = b.start(TraceKind.CALLER, parent.reference)
        child.link(parent.reference)
        parent.end(ExecutionOutcome.SUCCESS)
        child.end(ExecutionOutcome.SUCCESS)
        assertEquals(2, timing.recorded.size)
        assertNotEquals(timing.recorded[0].name, timing.recorded[1].name)
        assertNull(timing.recorded[1].detail.parentId)
    }

    @Test
    fun activeLimitDropsNewSpansAndRecoversWhenOneEnds() {
        val timing = Timing()
        val backend = BrowserUserTimingBackend(timing, 5, 1)
        val first = backend.start(TraceKind.CALLER, null)
        val dropped = backend.start(TraceKind.CALLER, null)
        dropped.link(first.reference)
        dropped.end(ExecutionOutcome.SUCCESS)
        first.end(ExecutionOutcome.SUCCESS)
        backend.start(TraceKind.CALLER, dropped.reference).end(ExecutionOutcome.SUCCESS)
        assertEquals(2, timing.recorded.size)
        assertNull(timing.recorded.last().detail.parentId)
    }

    @Test
    fun recordingAndCleanupFailuresDisableFurtherWritesWithoutEscaping() {
        for (stage in listOf("clock", "measure", "mark", "clear")) {
            val timing = Timing()
            val backend = BrowserUserTimingBackend(timing, 1, 5)
            val work = backend.start(TraceKind.SHARED_WORK, null)
            work.end(ExecutionOutcome.SUCCESS)
            val caller = backend.start(TraceKind.CALLER, null)
            timing.failure = stage
            if (stage == "mark") caller.link(work.reference) else caller.end(ExecutionOutcome.CANCELLED)
            val count = timing.recorded.size
            timing.failure = null
            caller.end(ExecutionOutcome.SUCCESS)
            backend.start(TraceKind.CALLER, null).end(ExecutionOutcome.SUCCESS)
            assertEquals(count, timing.recorded.size, stage)
            assertTrue("foreign" in timing.retained)
            if (stage != "clear") assertEquals(setOf("foreign"), timing.retained.keys)
        }
    }

    @Test
    fun invalidLimitsAreRejectedAndUnavailableTimingIsNoOp() {
        assertFailsWith<IllegalArgumentException> { BrowserUserTimingBackend(Timing(), 0, 1) }
        assertFailsWith<IllegalArgumentException> { BrowserUserTimingBackend(Timing(), 1, 0) }
        assertFailsWith<IllegalArgumentException> { BrowserUserTimingBackend(Timing(), -1, 1) }
        val backend = BrowserUserTimingBackend(null, 1, 1)
        val span = backend.start(TraceKind.CALLER, null)
        span.link(span.reference)
        span.end(ExecutionOutcome.SUCCESS)
    }

    @Test
    fun failedStartClockDisablesRecordingAndLinkRetentionIsBounded() {
        val failed = Timing().apply { failure = "clock" }
        val disabled = BrowserUserTimingBackend(failed, 1, 1)
        disabled.start(TraceKind.CALLER, null).end(ExecutionOutcome.SUCCESS)
        failed.failure = null
        disabled.start(TraceKind.CALLER, null).end(ExecutionOutcome.SUCCESS)
        assertTrue(failed.recorded.isEmpty())
        val timing = Timing()
        val backend = BrowserUserTimingBackend(timing, 2, 2)
        val work = backend.start(TraceKind.SHARED_WORK, null)
        val caller = backend.start(TraceKind.CALLER, null)
        repeat(10) { caller.link(work.reference) }
        assertEquals(3, timing.retained.size)
        assertEquals(8, timing.cleared.size)
        caller.end(ExecutionOutcome.SUCCESS)
        caller.link(work.reference)
        work.end(ExecutionOutcome.SUCCESS)
        assertEquals(12, timing.recorded.size)
        assertEquals(3, timing.retained.size)
    }

    @Test
    fun nativeUserTimingBindingRecordsPlainMetadataAndPreservesForeignEntries() {
        val performance: dynamic = js("globalThis.performance")
        val foreign = "browser-tracing-test-foreign"
        performance.mark(foreign)
        val names = mutableSetOf<String>()
        try {
            withWindowPerformance(performance) {
                val backend = BrowserUserTimingBackend(maxRetainedEntries = 2)
                val work = backend.start(TraceKind.SHARED_WORK, null)
                work.end(ExecutionOutcome.SUCCESS)
                val measures: dynamic = performance.getEntriesByType("measure")
                val workEntry = measures[measures.length - 1]
                val workId = workEntry.detail.id as String
                names += workEntry.name as String
                assertEquals("shared-work", workEntry.detail.kind as String)
                assertEquals("SUCCESS", workEntry.detail.outcome as String)
                assertTrue((workEntry.duration as Double) >= 0.0)
                val caller = backend.start(TraceKind.CALLER, work.reference)
                caller.link(work.reference)
                val marks: dynamic = performance.getEntriesByType("mark")
                val link = marks[marks.length - 1]
                names += link.name as String
                assertEquals(workId, link.detail.targetId as String)
                caller.end(ExecutionOutcome.CANCELLED)
                val updated: dynamic = performance.getEntriesByType("measure")
                val entry = updated[updated.length - 1]
                names += entry.name as String
                assertEquals(link.detail.id as String, entry.detail.id as String)
                assertEquals(workId, entry.detail.parentId as String)
                assertEquals("caller", entry.detail.kind as String)
                assertEquals("CANCELLED", entry.detail.outcome as String)
                assertEquals(0, performance.getEntriesByName(workEntry.name).length as Int)
                assertEquals(1, performance.getEntriesByName(foreign).length as Int)
                assertEquals("id,kind,outcome,parentId", js("Object").keys(entry.detail).unsafeCast<Array<String>>().sorted().joinToString(","))
            }
        } finally {
            names.forEach { performance.clearMeasures(it); performance.clearMarks(it) }
            performance.clearMarks(foreign)
        }
    }

    @Test
    fun missingWindowAndLegacyTimingDoNotKeepRecording() {
        if (js("typeof window === 'undefined'") as Boolean) {
            val backend = BrowserUserTimingBackend()
            backend.start(TraceKind.CALLER, null).end(ExecutionOutcome.SUCCESS)
        }
        val legacy: dynamic = js("({writes: 0, clears: 0, now: function() { return 0; }, measure: function() { this.writes++; }, mark: function() { this.writes++; }, clearMeasures: function() { this.clears++; }, clearMarks: function() { this.clears++; }})")
        withWindowPerformance(legacy) {
            val backend = BrowserUserTimingBackend()
            repeat(2) { backend.start(TraceKind.CALLER, null).end(ExecutionOutcome.SUCCESS) }
            assertEquals(1, legacy.writes as Int)
            assertEquals(1, legacy.clears as Int)
        }
    }

    private fun withWindowPerformance(performance: dynamic, block: () -> Unit) {
        val global: dynamic = js("globalThis")
        val hadWindow = js("typeof window !== 'undefined'") as Boolean
        val window: dynamic = if (hadWindow) global.window else js("({})")
        val objectApi: dynamic = js("Object")
        val descriptor: dynamic = objectApi.getOwnPropertyDescriptor(window, "performance")
        val replacement: dynamic = js("({configurable: true})")
        replacement.value = performance
        objectApi.defineProperty(window, "performance", replacement)
        if (!hadWindow) global.window = window
        try {
            block()
        } finally {
            if (descriptor != null) objectApi.defineProperty(window, "performance", descriptor)
            else js("Reflect").deleteProperty(window, "performance")
            if (!hadWindow) js("Reflect").deleteProperty(global, "window")
        }
    }

    @Test
    fun cancellingCallerDoesNotFinishSharedWork() = runTest {
        val timing = Timing()
        val backend = BrowserUserTimingBackend(timing, 10, 10)
        val scope = ResilientScope(StandardTestDispatcher(testScheduler))
        try {
            val policy = resilient(scope) {
                lifecycle(TracingLifecycle(backend))
                coalesce { key = "private-key" }
            }
            val gate = CompletableDeferred<Unit>()
            val caller = async { policy.execute { gate.await(); "private-result" } }
            runCurrent()
            caller.cancel()
            runCurrent()
            assertEquals(listOf("CANCELLED"), timing.recorded.filter { it.end != null }.map { it.detail.outcome })
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf("caller", "shared-work"), timing.recorded.filter { it.end != null }.map { it.detail.kind })
            assertEquals(listOf("CANCELLED", "SUCCESS"), timing.recorded.filter { it.end != null }.map { it.detail.outcome })
            assertEquals(1, timing.recorded.count { it.detail.targetId != null })
            assertFalse(timing.recorded.toString().contains("private"))
        } finally {
            scope.close()
        }
    }
}
