package com.santimattius.resilient.coalescing

import com.santimattius.resilient.composition.ResilientScope
import com.santimattius.resilient.composition.resilientFor
import com.santimattius.resilient.telemetry.CallerObservation
import com.santimattius.resilient.telemetry.ExecutionLifecycle
import com.santimattius.resilient.telemetry.ExecutionOutcome
import com.santimattius.resilient.telemetry.WorkObservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CoalescingLifecycleImmediateTest {
    @Test
    fun `immediate completion permits finish reentry and links to completed work`() =
        runBlocking {
            ResilientScope(Dispatchers.Unconfined).use { scope ->
                val finished = mutableMapOf<WorkObservation, MutableList<ExecutionOutcome>>()
                val linked = mutableListOf<WorkObservation>()
                val wasFinishedAtLink = mutableListOf<Boolean>()
                var starts = 0
                var reentrantResult: Int? = null
                var outerWork: WorkObservation? = null
                lateinit var invoke: suspend (String) -> Int
                val observer =
                    object : ExecutionLifecycle {
                        override fun startCaller(context: CoroutineContext) =
                            object : CallerObservation {
                                override fun joined(work: WorkObservation) {
                                    linked += work
                                    wasFinishedAtLink += finished.containsKey(work)
                                }

                                override fun finish(outcome: ExecutionOutcome) = Unit
                            }

                        override fun startSharedWork(): WorkObservation {
                            starts++
                            val reenter = starts == 1
                            return object : WorkObservation {
                                override fun finish(outcome: ExecutionOutcome) {
                                    finished.getOrPut(this) { mutableListOf() } += outcome
                                    if (reenter) {
                                        reentrantResult = runBlocking { withTimeout(5000) { invoke("nested") } }
                                    }
                                }
                            }.also { if (reenter) outerWork = it }
                        }
                    }
                val policy =
                    resilientFor<String>(scope) {
                        lifecycle(observer)
                        coalesce { }
                        coalesceKeyFor { it }
                    }
                invoke = { key -> policy.execute(key) { 1 } }
                assertEquals(1, invoke("outer"))
                assertEquals(1, invoke("outer"))
                assertEquals(1, reentrantResult)
                assertEquals(3, starts)
                assertEquals(3, finished.size)
                finished.values.forEach { assertEquals(listOf(ExecutionOutcome.SUCCESS), it) }
                assertEquals(finished.keys, linked.toSet())
                assertEquals(3, linked.size)
                // Unconfined's event loop may queue the nested work until its caller awaits.
                // Only the outer creator is deliberately guaranteed to link after completion.
                assertEquals(true, wasFinishedAtLink[linked.indexOf(outerWork)])
                assertTrue(currentCoroutineContext().isActive)
            }
        }

    @Test
    fun `owner closure during start finishes once and cleans reservation`() =
        runBlocking {
            ResilientScope(Dispatchers.Unconfined).use { scope ->
                val finished = mutableMapOf<WorkObservation, MutableList<ExecutionOutcome>>()
                val linked = mutableListOf<WorkObservation>()
                var starts = 0
                var blockCalls = 0
                val observer =
                    object : ExecutionLifecycle {
                        override fun startCaller(context: CoroutineContext) =
                            object : CallerObservation {
                                override fun joined(work: WorkObservation) {
                                    linked += work
                                }

                                override fun finish(outcome: ExecutionOutcome) = Unit
                            }

                        override fun startSharedWork(): WorkObservation {
                            starts++
                            scope.close()
                            return object : WorkObservation {
                                override fun finish(outcome: ExecutionOutcome) {
                                    finished.getOrPut(this) { mutableListOf() } += outcome
                                }
                            }
                        }
                    }
                val policy =
                    resilientFor<String>(scope) {
                        lifecycle(observer)
                        coalesce { }
                        coalesceKeyFor { it }
                    }
                repeat(2) {
                    assertFailsWith<CancellationException> {
                        policy.execute("same") {
                            blockCalls++
                            1
                        }
                    }
                }
                assertEquals(0, blockCalls)
                assertEquals(2, starts)
                assertEquals(2, finished.size)
                finished.values.forEach { assertEquals(listOf(ExecutionOutcome.CANCELLED), it) }
                assertEquals(finished.keys, linked.toSet())
                assertEquals(2, linked.size)
                assertTrue(currentCoroutineContext().isActive)
            }
        }
}
