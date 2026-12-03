package com.santimattius.resilient.tracing

import com.santimattius.resilient.annotations.ResilientExperimentalApi
import com.santimattius.resilient.composition.ResilientScope
import com.santimattius.resilient.composition.resilient
import com.santimattius.resilient.composition.resilientFor
import com.santimattius.resilient.fallback.FallbackConfig
import com.santimattius.resilient.telemetry.ExecutionObservationContext
import com.santimattius.resilient.telemetry.ExecutionOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds

@OptIn(ResilientExperimentalApi::class, ExperimentalCoroutinesApi::class)
class TracingLifecycleTest {
    private class Ref : TraceReference

    private class Backend : TraceBackend {
        val spans = mutableListOf<Span>()
        var failure: String? = null

        inner class Span(
            val kind: TraceKind,
            val parent: TraceReference?,
        ) : TraceSpan {
            private val ref = Ref()
            val links = mutableListOf<TraceReference>()
            val outcomes = mutableListOf<ExecutionOutcome>()
            override val reference: TraceReference get() {
                if (failure == "reference") throw CancellationException("backend")
                return ref
            }

            override fun link(target: TraceReference) {
                links += target
                if (failure == "link") throw CancellationException("backend")
            }

            override fun end(outcome: ExecutionOutcome) {
                outcomes += outcome
                if (failure == "end" || failure == "reference") throw CancellationException("backend")
            }
        }

        override fun start(
            kind: TraceKind,
            parent: TraceReference?,
        ): TraceSpan {
            if (failure == "start") throw CancellationException("backend")
            return Span(kind, parent).also { spans += it }
        }
    }

    @Test
    fun `typed and untyped outcomes contain no operation data`() =
        runTest {
            for (typed in listOf(false, true)) {
                ResilientScope().use { scope ->
                    val backend = Backend()
                    val legacy = resilient(scope) { lifecycle(TracingLifecycle(backend)) }
                    val policy = resilientFor<Unit>(scope) { lifecycle(TracingLifecycle(backend)) }

                    suspend fun run(block: suspend () -> Int): Int = if (typed) policy.execute(Unit) { block() } else legacy.execute(block)
                    assertEquals(7, run { 7 })
                    val failure = IllegalStateException("private")
                    assertSame(failure, assertFailsWith<IllegalStateException> { run { throw failure } })
                    val cancellation = CancellationException("private")
                    assertSame(cancellation, assertFailsWith<CancellationException> { run { throw cancellation } })
                    assertEquals(List(3) { TraceKind.CALLER }, backend.spans.map { it.kind })
                    assertEquals(
                        listOf(ExecutionOutcome.SUCCESS, ExecutionOutcome.FAILURE, ExecutionOutcome.CANCELLED),
                        backend.spans.map {
                            it.outcomes.single()
                        },
                    )
                    assertEquals(List(3) { null }, backend.spans.map { it.parent })
                }
            }
        }

    @Test
    fun `nested context restores and explicit compatible parent takes precedence`() =
        runTest {
            ResilientScope().use { scope ->
                val backend = Backend()
                val lifecycle = TracingLifecycle(backend)
                val explicit = Ref()
                val policy = resilient(scope) { lifecycle(lifecycle) }
                policy.execute {
                    val outer = currentCoroutineContext()[ExecutionObservationContext]
                    policy.execute { }
                    assertSame(outer, currentCoroutineContext()[ExecutionObservationContext])
                    withContext(TraceParent(backend, explicit)) { policy.execute { } }
                    assertSame(outer, currentCoroutineContext()[ExecutionObservationContext])
                }
                assertNull(currentCoroutineContext()[ExecutionObservationContext])
                assertSame(backend.spans[0].reference, backend.spans[1].parent)
                assertSame(explicit, backend.spans[2].parent)
                assertEquals(List(3) { listOf(ExecutionOutcome.SUCCESS) }, backend.spans.map { it.outcomes })
            }
        }

    @Test
    fun `unrelated backend references never cross boundary`() =
        runTest {
            ResilientScope().use { scope ->
                val a = Backend()
                val b = Backend()
                val outer = resilient(scope) { lifecycle(TracingLifecycle(a)) }
                val inner = resilient(scope) { lifecycle(TracingLifecycle(b)) }
                outer.execute { withContext(TraceParent(a, Ref())) { inner.execute { 1 } } }
                assertNull(b.spans.single().parent)
            }
        }

    @Test
    fun `five callers link to independent shared work`() =
        runTest {
            val scope = ResilientScope(StandardTestDispatcher(testScheduler))
            val backend = Backend()
            val policy =
                resilient(scope) {
                    lifecycle(TracingLifecycle(backend))
                    coalesce { key = "private" }
                }
            val gate = CompletableDeferred<Unit>()
            val calls =
                List(5) {
                    async {
                        policy.execute {
                            gate.await()
                            7
                        }
                    }
                }
            runCurrent()
            gate.complete(Unit)
            assertEquals(List(5) { 7 }, calls.awaitAll())
            val work = backend.spans.single { it.kind == TraceKind.SHARED_WORK }
            val callers = backend.spans.filter { it.kind == TraceKind.CALLER }
            assertNull(work.parent)
            assertEquals(5, callers.size)
            callers.forEach {
                assertEquals(listOf(work.reference), it.links)
                assertEquals(listOf(ExecutionOutcome.SUCCESS), it.outcomes)
            }
            assertEquals(listOf(ExecutionOutcome.SUCCESS), work.outcomes)
            scope.close()
        }

    @Test
    fun `late link remains valid after shared work ends`() {
        val backend = Backend()
        val lifecycle = TracingLifecycle(backend)
        val work = lifecycle.startSharedWork()
        work.finish(ExecutionOutcome.SUCCESS)
        val caller = lifecycle.startCaller(kotlin.coroutines.EmptyCoroutineContext)
        caller.joined(work)
        caller.finish(ExecutionOutcome.SUCCESS)
        assertEquals(listOf(backend.spans[0].reference), backend.spans[1].links)
        assertEquals(listOf(ExecutionOutcome.SUCCESS), backend.spans[0].outcomes)
    }

    @Test
    fun `successful cache and fallback are traced as success`() =
        runTest {
            ResilientScope().use { scope ->
                val backend = Backend()
                val policy =
                    resilient(scope) {
                        lifecycle(TracingLifecycle(backend))
                        cache {
                            key = "private"
                            ttl = 60.seconds
                        }
                        fallback(FallbackConfig<Any?> { 9 })
                    }
                assertEquals(9, policy.execute<Int> { error("private") })
                assertEquals(3, policy.execute { 3 })
                assertEquals(3, policy.execute<Int> { error("cache miss") })
                assertEquals(List(3) { listOf(ExecutionOutcome.SUCCESS) }, backend.spans.map { it.outcomes })
            }
        }

    @Test
    fun `backend failures and cleanup cannot replace operation result or cancellation`() =
        runTest {
            for (stage in listOf("start", "reference", "link", "end")) {
                val scope = ResilientScope(StandardTestDispatcher(testScheduler))
                val backend = Backend().apply { failure = stage }
                val policy =
                    resilient(scope) {
                        lifecycle(TracingLifecycle(backend))
                        coalesce { key = "k" }
                    }
                assertEquals(7, policy.execute { 7 })
                val cancellation = CancellationException("operation")
                val thrown = assertFailsWith<CancellationException> { policy.execute<Int> { throw cancellation } }
                // Compare the exact existing coalescing boundary behavior, not a relaxed either/or.
                // Coroutine stack-trace recovery can copy the shared Deferred's exception on JVM.
                val baselineCancellation = CancellationException("operation")
                val hookless = resilient(scope) { coalesce { key = "k" } }
                val baseline =
                    assertFailsWith<CancellationException> {
                        hookless.execute<Int> { throw baselineCancellation }
                    }
                assertEquals(baseline::class, thrown::class)
                assertEquals(baseline.message, thrown.message)
                assertEquals(baseline === baselineCancellation, thrown === cancellation)
                assertEquals(baseline.cause === baselineCancellation, thrown.cause === cancellation)
                if (stage == "reference") assertEquals(listOf(ExecutionOutcome.FAILURE), backend.spans.first().outcomes)
                scope.close()
            }
        }
}
