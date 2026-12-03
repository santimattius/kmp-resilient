package com.santimattius.resilient.coalescing

import com.santimattius.resilient.composition.ResilientScope
import com.santimattius.resilient.composition.resilientFor
import com.santimattius.resilient.telemetry.CallerObservation
import com.santimattius.resilient.telemetry.ExecutionLifecycle
import com.santimattius.resilient.telemetry.ExecutionOutcome
import com.santimattius.resilient.telemetry.WorkObservation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals

class CoalescingLifecycleConcurrencyTest {
    @Test
    fun `completion racing joins still finishes every work and links every caller`() =
        runBlocking {
            val scope = ResilientScope(Dispatchers.Default)
            val starts = AtomicInteger()
            val finishes = AtomicInteger()
            val links = AtomicInteger()
            val observer =
                object : ExecutionLifecycle {
                    override fun startCaller(context: CoroutineContext): CallerObservation =
                        object : CallerObservation {
                            override fun joined(work: WorkObservation) {
                                links.incrementAndGet()
                            }

                            override fun finish(outcome: ExecutionOutcome) = Unit
                        }

                    override fun startSharedWork(): WorkObservation {
                        starts.incrementAndGet()
                        return object : WorkObservation {
                            override fun finish(outcome: ExecutionOutcome) {
                                finishes.incrementAndGet()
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
            val release = CompletableDeferred<Unit>()
            val jobs =
                List(100) {
                    async(Dispatchers.Default) {
                        release.await()
                        policy.execute("k") {
                            yield()
                            1
                        }
                    }
                }
            release.complete(Unit)
            assertEquals(List(100) { 1 }, jobs.awaitAll())
            withTimeout(5000) { while (finishes.get() != starts.get()) yield() }
            assertEquals(100, links.get())
            val before = starts.get()
            assertEquals(1, policy.execute("k") { 1 })
            assertEquals(before + 1, starts.get())
            scope.close()
        }

    @Test
    fun `callbacks permit reentrant different key and concurrent joins finish once`() =
        runBlocking {
            val scope = ResilientScope(Dispatchers.Default)
            val starts = AtomicInteger()
            val finishes = AtomicInteger()
            val links = AtomicInteger()
            val first = AtomicBoolean(true)
            val allJoined = CompletableDeferred<Unit>()
            val twoFinished = CompletableDeferred<Unit>()
            val threeFinished = CompletableDeferred<Unit>()
            lateinit var invoke: suspend (String) -> Int
            val observer =
                object : ExecutionLifecycle {
                    override fun startCaller(context: CoroutineContext): CallerObservation =
                        object : CallerObservation {
                            override fun joined(work: WorkObservation) {
                                if (links.incrementAndGet() == 21) allJoined.complete(Unit)
                            }

                            override fun finish(outcome: ExecutionOutcome) = Unit
                        }

                    override fun startSharedWork(): WorkObservation {
                        starts.incrementAndGet()
                        if (first.compareAndSet(true, false)) {
                            runBlocking { withTimeout(5000) { assertEquals(1, invoke("nested")) } }
                        }
                        return object : WorkObservation {
                            override fun finish(outcome: ExecutionOutcome) {
                                when (finishes.incrementAndGet()) {
                                    2 -> twoFinished.complete(Unit)
                                    3 -> threeFinished.complete(Unit)
                                }
                            }
                        }
                    }
                }
            val gate = CompletableDeferred<Unit>()
            val policy =
                resilientFor<String>(scope) {
                    lifecycle(observer)
                    coalesce { }
                    coalesceKeyFor { it }
                }
            invoke = { key ->
                policy.execute(key) {
                    if (key != "nested") gate.await()
                    1
                }
            }
            val jobs = List(20) { async(Dispatchers.Default) { invoke("same") } }
            withTimeout(5000) { allJoined.await() }
            gate.complete(Unit)
            assertEquals(List(20) { 1 }, jobs.awaitAll())
            withTimeout(5000) { twoFinished.await() }
            assertEquals(2, starts.get())
            assertEquals(2, finishes.get())
            assertEquals(21, links.get())
            assertEquals(1, invoke("fresh"))
            withTimeout(5000) { threeFinished.await() }
            assertEquals(3, starts.get())
            assertEquals(3, finishes.get())
            scope.close()
        }
}
