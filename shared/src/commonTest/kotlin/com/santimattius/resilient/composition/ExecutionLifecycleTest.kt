package com.santimattius.resilient.composition

import com.santimattius.resilient.annotations.ResilientExperimentalApi
import com.santimattius.resilient.deadline.ResilientDeadline
import com.santimattius.resilient.fallback.FallbackConfig
import com.santimattius.resilient.telemetry.CallerObservation
import com.santimattius.resilient.telemetry.ExecutionLifecycle
import com.santimattius.resilient.telemetry.ExecutionObservationContext
import com.santimattius.resilient.telemetry.ExecutionOutcome
import com.santimattius.resilient.telemetry.WorkObservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds

@OptIn(ResilientExperimentalApi::class, ExperimentalCoroutinesApi::class)
class ExecutionLifecycleTest {
    private class Recorder : ExecutionLifecycle {
        val outcomes = mutableListOf<ExecutionOutcome>()
        val parents = mutableListOf<ExecutionObservationContext?>()
        val callers = mutableListOf<CallerObservation>()

        override fun startCaller(context: CoroutineContext): CallerObservation {
            parents += context[ExecutionObservationContext]
            return object : CallerObservation {
                override fun joined(work: WorkObservation) = Unit

                override fun finish(outcome: ExecutionOutcome) {
                    outcomes += outcome
                }
            }.also { callers += it }
        }

        override fun startSharedWork(): WorkObservation = error("No coalescing configured")
    }

    @Test
    fun `typed and legacy executions report outcomes and preserve original failures`() =
        runTest {
            for (typed in listOf(false, true)) {
                ResilientScope().use { scope ->
                    val recorder = Recorder()
                    val template = resilienceTemplate { lifecycle(recorder) }
                    val legacy = resilient(scope) { include(template) }
                    val policy = resilientFor<Unit>(scope) { include(template) }

                    suspend fun run(block: suspend () -> Int): Int = if (typed) policy.execute(Unit) { block() } else legacy.execute(block)
                    assertEquals(
                        7,
                        run {
                            assertSame(recorder.callers.last(), currentCoroutineContext()[ExecutionObservationContext]?.observation)
                            7
                        },
                    )
                    val failure = IllegalStateException("private failure")
                    assertSame(failure, assertFailsWith<IllegalStateException> { run { throw failure } })
                    val cancelled = CancellationException("private cancellation")
                    assertSame(cancelled, assertFailsWith<CancellationException> { run { throw cancelled } })
                    assertEquals(listOf(ExecutionOutcome.SUCCESS, ExecutionOutcome.FAILURE, ExecutionOutcome.CANCELLED), recorder.outcomes)
                    assertNull(currentCoroutineContext()[ExecutionObservationContext])
                    legacy.close()
                    policy.close()
                }
            }
        }

    @Test
    fun `job cancellation preserves boundary failure and finishes once`() =
        runTest {
            ResilientScope().use { scope ->
                val recorder = Recorder()
                val policy = resilient(scope) { lifecycle(recorder) }
                var fromBlock: CancellationException? = null
                var fromPolicy: CancellationException? = null
                val caller =
                    launch {
                        try {
                            policy.execute<Unit> {
                                try {
                                    awaitCancellation()
                                } catch (error: CancellationException) {
                                    fromBlock = error
                                    throw error
                                }
                            }
                        } catch (error: CancellationException) {
                            fromPolicy = error
                            throw error
                        }
                    }
                runCurrent()
                caller.cancel(CancellationException("caller cancelled"))
                caller.join()
                kotlin.test.assertNotNull(fromBlock)
                assertSame(fromBlock, fromPolicy)
                assertEquals(listOf(ExecutionOutcome.CANCELLED), recorder.outcomes)
                assertNull(currentCoroutineContext()[ExecutionObservationContext])
                policy.close()
            }
        }

    @Test
    fun `nested calls receive parent and restore context`() =
        runTest {
            ResilientScope().use { scope ->
                val recorder = Recorder()
                val policy = resilient(scope) { lifecycle(recorder) }
                policy.execute {
                    val outer = currentCoroutineContext()[ExecutionObservationContext]
                    policy.execute { assertSame(outer, recorder.parents.last()) }
                    assertSame(outer, currentCoroutineContext()[ExecutionObservationContext])
                }
                assertEquals(listOf(ExecutionOutcome.SUCCESS, ExecutionOutcome.SUCCESS), recorder.outcomes)
                assertNull(currentCoroutineContext()[ExecutionObservationContext])
            }
        }

    @Test
    fun `cache and fallback return composed success and expired deadline is cancelled`() =
        runTest {
            ResilientScope().use { scope ->
                val recorder = Recorder()
                val policy =
                    resilient(scope) {
                        lifecycle(recorder)
                        cache {
                            key = "fixed"
                            ttl = 60.seconds
                        }
                        fallback(FallbackConfig<Any?> { 9 })
                    }
                assertEquals(9, policy.execute<Int> { error("private") })
                assertEquals(3, policy.execute { 3 })
                assertEquals(3, policy.execute<Int> { error("cache must win") })
                withContext(ResilientDeadline.after((-1).seconds)) {
                    assertFailsWith<CancellationException> { policy.execute { error("must not run") } }
                }
                assertEquals(List(3) { ExecutionOutcome.SUCCESS } + ExecutionOutcome.CANCELLED, recorder.outcomes)
                policy.close()
            }
        }

    @Test
    fun `observer failures including cancellation never replace operation result or exception`() =
        runTest {
            for (failStart in listOf(false, true)) {
                ResilientScope().use { scope ->
                    var finishes = 0
                    val observer =
                        object : ExecutionLifecycle {
                            override fun startCaller(context: CoroutineContext): CallerObservation {
                                if (failStart) throw CancellationException("observer start")
                                return object : CallerObservation {
                                    override fun joined(work: WorkObservation) = Unit

                                    override fun finish(outcome: ExecutionOutcome) {
                                        finishes++
                                        throw CancellationException("observer finish")
                                    }
                                }
                            }

                            override fun startSharedWork(): WorkObservation = error("unused")
                        }
                    val policy = resilient(scope) { lifecycle(observer) }
                    assertEquals(42, policy.execute { 42 })
                    val original = IllegalArgumentException("operation")
                    assertSame(original, assertFailsWith<IllegalArgumentException> { policy.execute { throw original } })
                    assertEquals(if (failStart) 0 else 2, finishes)
                }
            }
        }

    @Test
    fun `hookless execution adds no observation context and template overlay selects latest observer`() =
        runTest {
            ResilientScope().use { scope ->
                resilient(scope) {}.execute { assertNull(currentCoroutineContext()[ExecutionObservationContext]) }
                val first = Recorder()
                val second = Recorder()
                val template = resilienceTemplate { lifecycle(first) }
                resilientFor<Unit>(scope) {
                    include(template)
                    lifecycle(second)
                }.execute(Unit) { 1 }
                assertEquals(emptyList(), first.outcomes)
                assertEquals(listOf(ExecutionOutcome.SUCCESS), second.outcomes)
            }
        }
}
