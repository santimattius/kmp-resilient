package com.santimattius.resilient.coalescing

import com.santimattius.resilient.composition.ResilientScope
import com.santimattius.resilient.composition.resilient
import com.santimattius.resilient.telemetry.CallerObservation
import com.santimattius.resilient.telemetry.ExecutionLifecycle
import com.santimattius.resilient.telemetry.ExecutionOutcome
import com.santimattius.resilient.telemetry.WorkObservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CoalescingLifecycleRaceRegressionTest {
    private class Recorder : ExecutionLifecycle {
        val callers = mutableListOf<Caller>()
        val works = mutableListOf<Work>()
        var onStart: () -> Unit = {}
        var onFinish: () -> Unit = {}

        inner class Caller : CallerObservation {
            val links = mutableListOf<WorkObservation>()
            val outcomes = mutableListOf<ExecutionOutcome>()

            override fun joined(work: WorkObservation) {
                links += work
            }

            override fun finish(outcome: ExecutionOutcome) {
                outcomes += outcome
            }
        }

        inner class Work : WorkObservation {
            val outcomes = mutableListOf<ExecutionOutcome>()

            override fun finish(outcome: ExecutionOutcome) {
                outcomes += outcome
                if (this === works.first()) onFinish()
            }
        }

        override fun startCaller(context: CoroutineContext): CallerObservation = Caller().also { callers += it }

        override fun startSharedWork(): WorkObservation =
            Work().also {
                works += it
                if (works.size == 1) onStart()
            }
    }

    @Test
    fun `new call during completion does not reuse completed work`() =
        runBlocking {
            ResilientScope(Dispatchers.Unconfined).use { scope ->
                val recorder = Recorder()
                val policy =
                    resilient(scope) {
                        lifecycle(recorder)
                        coalesce { key = "k" }
                    }
                var executions = 0
                lateinit var next: Deferred<Int>
                recorder.onFinish = {
                    next =
                        async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                            policy.execute {
                                executions++
                                2
                            }
                        }
                }
                val first =
                    policy.execute {
                        executions++
                        1
                    }
                assertEquals(1, first)
                assertEquals(2, next.await())
                assertEquals(2, executions)
                assertEquals(2, recorder.works.size)
                assertEquals(2, recorder.callers.size)
                recorder.callers.forEachIndexed { index, caller ->
                    assertEquals(listOf<WorkObservation>(recorder.works[index]), caller.links)
                    assertEquals(listOf(ExecutionOutcome.SUCCESS), caller.outcomes)
                }
                recorder.works.forEach { assertEquals(listOf(ExecutionOutcome.SUCCESS), it.outcomes) }
            }
        }

    @Test
    fun `cancelled selected waiter links before work publication`() =
        runBlocking {
            ResilientScope(Dispatchers.Unconfined).use { scope ->
                val recorder = Recorder()
                val policy =
                    resilient(scope) {
                        lifecycle(recorder)
                        coalesce { key = "k" }
                    }
                val signal = CompletableDeferred<Unit>()
                val cancel = CancellationException("external owner")
                var executions = 0
                lateinit var waiter: Deferred<Int>
                val owner =
                    launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        signal.await()
                        waiter =
                            async(start = CoroutineStart.UNDISPATCHED) {
                                policy.execute {
                                    executions++
                                    2
                                }
                            }
                        waiter.cancel(cancel)
                    }
                recorder.onStart = {
                    signal.complete(Unit)
                    Unit
                }
                assertEquals(
                    1,
                    policy.execute {
                        executions++
                        1
                    },
                )
                owner.join()
                assertEquals("external owner", assertFailsWith<CancellationException> { waiter.await() }.message)
                assertEquals(1, executions)
                assertEquals(1, recorder.works.size)
                assertEquals(2, recorder.callers.size)
                recorder.callers.forEach { assertEquals(listOf<WorkObservation>(recorder.works.single()), it.links) }
                assertEquals(listOf(ExecutionOutcome.SUCCESS), recorder.callers[0].outcomes)
                assertEquals(listOf(ExecutionOutcome.CANCELLED), recorder.callers[1].outcomes)
                assertEquals(listOf(ExecutionOutcome.SUCCESS), recorder.works.single().outcomes)
            }
        }
}
