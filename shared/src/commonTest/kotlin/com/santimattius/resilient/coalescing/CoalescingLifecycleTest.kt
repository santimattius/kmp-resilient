package com.santimattius.resilient.coalescing

import com.santimattius.resilient.annotations.ResilientExperimentalApi
import com.santimattius.resilient.composition.ResilientScope
import com.santimattius.resilient.composition.resilient
import com.santimattius.resilient.composition.resilientFor
import com.santimattius.resilient.deadline.ResilientDeadline
import com.santimattius.resilient.telemetry.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class, ResilientExperimentalApi::class)
class CoalescingLifecycleTest {
    private class Recorder : ExecutionLifecycle {
        val callers = mutableListOf<Caller>()
        val works = mutableListOf<Work>()

        inner class Caller : CallerObservation {
            val links = mutableListOf<WorkObservation>()

            override fun joined(work: WorkObservation) {
                links += work
            }

            override fun finish(outcome: ExecutionOutcome) = Unit
        }

        inner class Work : WorkObservation {
            val outcomes = mutableListOf<ExecutionOutcome>()

            override fun finish(outcome: ExecutionOutcome) {
                outcomes += outcome
            }
        }

        override fun startCaller(context: CoroutineContext): CallerObservation = Caller().also { callers += it }

        override fun startSharedWork(): WorkObservation = Work().also { works += it }
    }

    @Test
    fun `work outcome covers failures cancellation and pre-cancelled scope`() =
        runTest {
            for (mode in 0..2) {
                val scope = ResilientScope(StandardTestDispatcher(testScheduler))
                val recorder = Recorder()
                val policy =
                    resilient(scope) {
                        lifecycle(recorder)
                        coalesce { key = "k" }
                    }
                if (mode == 2) scope.close()
                if (mode == 0) {
                    assertFailsWith<IllegalStateException> { policy.execute<Int> { error("private") } }
                } else {
                    assertFailsWith<CancellationException> { policy.execute<Int> { throw CancellationException("private") } }
                }
                assertEquals(
                    listOf(
                        if (mode ==
                            0
                        ) {
                            ExecutionOutcome.FAILURE
                        } else {
                            ExecutionOutcome.CANCELLED
                        },
                    ),
                    recorder.works.single().outcomes,
                )
                scope.close()
            }
        }

    @Test
    fun `cancelled creator and waiter do not cancel work`() =
        runTest {
            val scope = ResilientScope(StandardTestDispatcher(testScheduler))
            val recorder = Recorder()
            val policy =
                resilient(scope) {
                    lifecycle(recorder)
                    coalesce { key = "k" }
                }
            val gate = CompletableDeferred<Unit>()
            val creator =
                async {
                    policy.execute {
                        gate.await()
                        7
                    }
                }
            runCurrent()
            val waiter = async { policy.execute { 99 } }
            val survivor = async { policy.execute { 100 } }
            runCurrent()
            creator.cancelAndJoin()
            waiter.cancelAndJoin()
            gate.complete(Unit)
            assertEquals(7, survivor.await())
            assertEquals(3, recorder.callers.size)
            recorder.callers.forEach { assertEquals(1, it.links.size) }
            assertEquals(listOf(ExecutionOutcome.SUCCESS), recorder.works.single().outcomes)
            scope.close()
        }

    @Test
    fun `throwing shared callbacks do not change operation`() =
        runTest {
            for (stage in 0..2) {
                val scope = ResilientScope(StandardTestDispatcher(testScheduler))
                var starts = 0
                var joins = 0
                var finishes = 0
                val observer =
                    object : ExecutionLifecycle {
                        override fun startCaller(context: CoroutineContext) =
                            object : CallerObservation {
                                override fun joined(work: WorkObservation) {
                                    joins++
                                    if (stage == 1) throw CancellationException("observer")
                                }

                                override fun finish(outcome: ExecutionOutcome) = Unit
                            }

                        override fun startSharedWork(): WorkObservation {
                            starts++
                            if (stage == 0) throw CancellationException("observer")
                            return object : WorkObservation {
                                override fun finish(outcome: ExecutionOutcome) {
                                    finishes++
                                    if (stage ==
                                        2
                                    ) {
                                        throw CancellationException("observer")
                                    }
                                }
                            }
                        }
                    }
                val policy =
                    resilient(scope) {
                        lifecycle(observer)
                        coalesce { key = "k" }
                    }
                assertEquals(7, policy.execute { 7 })
                assertFailsWith<IllegalArgumentException> { policy.execute<Int> { throw IllegalArgumentException("operation") } }
                assertEquals(2, starts)
                assertEquals(2, joins)
                assertEquals(if (stage == 0) 0 else 2, finishes)
                scope.close()
            }
        }

    @Test
    fun `shared work does not inherit caller job deadline or custom context`() =
        runTest {
            val scope = ResilientScope(StandardTestDispatcher(testScheduler))
            val recorder = Recorder()
            val policy =
                resilient(scope) {
                    lifecycle(recorder)
                    coalesce { key = "k" }
                }
            withContext(CoroutineName("private") + ResilientDeadline.after(60.seconds)) {
                val callerJob = currentCoroutineContext()[Job]
                policy.execute {
                    assertNotSame(callerJob, currentCoroutineContext()[Job])
                    assertNull(currentCoroutineContext()[CoroutineName])
                    assertNull(currentCoroutineContext()[ResilientDeadline])
                    assertSame(recorder.works.single(), currentCoroutineContext()[ExecutionObservationContext]?.observation)
                }
            }
            scope.close()
        }

    @Test
    fun `typed keys preserve deduplication and nested caller sees shared work`() =
        runTest {
            val scope = ResilientScope(StandardTestDispatcher(testScheduler))
            val recorder = Recorder()
            var nestedParent: Any? = null
            val nested =
                resilient(scope) {
                    lifecycle(
                        object : ExecutionLifecycle {
                            override fun startCaller(context: CoroutineContext): CallerObservation {
                                nestedParent = context[ExecutionObservationContext]?.observation
                                return object : CallerObservation {
                                    override fun joined(work: WorkObservation) = Unit

                                    override fun finish(outcome: ExecutionOutcome) = Unit
                                }
                            }

                            override fun startSharedWork(): WorkObservation = error("unused")
                        },
                    )
                }
            val policy =
                resilientFor<String>(scope) {
                    lifecycle(recorder)
                    coalesce { }
                    coalesceKeyFor { it }
                }
            val gate = CompletableDeferred<Unit>()
            val a =
                async {
                    policy.execute("a") {
                        nested.execute {
                            gate.await()
                            it
                        }
                    }
                }
            val same = async { policy.execute("a") { "wrong" } }
            val different =
                async {
                    policy.execute("b") {
                        gate.await()
                        it
                    }
                }
            runCurrent()
            assertEquals(2, recorder.works.size)
            assertSame(recorder.works.first(), nestedParent)
            gate.complete(Unit)
            assertEquals(listOf("a", "a", "b"), awaitAll(a, same, different))
            assertEquals(listOf(ExecutionOutcome.SUCCESS), recorder.works.first().outcomes)
            assertEquals(listOf(ExecutionOutcome.SUCCESS), recorder.works.last().outcomes)
            scope.close()
        }

    @Test
    fun `all callers link to one independently observed work`() =
        runTest {
            val scope = ResilientScope(StandardTestDispatcher(testScheduler))
            val recorder = Recorder()
            val policy =
                resilient(scope) {
                    lifecycle(recorder)
                    coalesce { key = "same" }
                }
            val gate = CompletableDeferred<Unit>()
            var executions = 0
            val jobs =
                List(5) {
                    async {
                        policy.execute {
                            executions++
                            assertSame(recorder.works.single(), currentCoroutineContext()[ExecutionObservationContext]?.observation)
                            gate.await()
                            42
                        }
                    }
                }
            runCurrent()
            assertEquals(1, recorder.works.size)
            assertEquals(5, recorder.callers.size)
            recorder.callers.forEach { assertEquals(listOf<WorkObservation>(recorder.works.single()), it.links) }
            gate.complete(Unit)
            assertEquals(List(5) { 42 }, jobs.awaitAll())
            assertEquals(1, executions)
            assertEquals(listOf(ExecutionOutcome.SUCCESS), recorder.works.single().outcomes)
            scope.close()
        }
}
