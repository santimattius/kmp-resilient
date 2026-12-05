package com.santimattius.resilient

import com.santimattius.resilient.circuitbreaker.CircuitBreakerRegistry
import com.santimattius.resilient.circuitbreaker.CircuitState
import com.santimattius.resilient.composition.ResilientScope
import com.santimattius.resilient.composition.resilient
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

class CircuitBreakerStateFlowTest {

    @Test
    fun `given policy without circuit breaker when reading circuitBreakerState then it is null`() = runTest {
        val policy = resilient(ResilientScope()) { }

        assertNull(policy.circuitBreakerState)
    }

    @Test
    fun `given inline circuit breaker when it opens then a late reader sees OPEN`() = runTest {
        val policy = resilient(ResilientScope()) {
            circuitBreaker {
                failureThreshold = 1
                timeout = 10.minutes
            }
        }
        val state = assertNotNull(policy.circuitBreakerState)
        assertEquals(CircuitState.CLOSED, state.value)

        assertFailsWith<IllegalStateException> { policy.execute<Unit> { throw IllegalStateException("boom") } }

        assertEquals(CircuitState.OPEN, assertNotNull(policy.circuitBreakerState).value)
        assertEquals(CircuitState.OPEN, state.value)
    }

    @Test
    fun `given two policies sharing a named breaker when one opens it then both report OPEN`() = runTest {
        val registry = CircuitBreakerRegistry()
        fun build() = resilient(ResilientScope()) {
            circuitBreakerNamed(registry, "payments") {
                failureThreshold = 1
                timeout = 10.minutes
            }
        }
        val first = build()
        val second = build()

        assertFailsWith<IllegalStateException> { second.execute<Unit> { throw IllegalStateException("boom") } }

        assertEquals(CircuitState.OPEN, assertNotNull(first.circuitBreakerState).value)
        assertEquals(CircuitState.OPEN, assertNotNull(second.circuitBreakerState).value)
    }

    @Test
    fun `given a custom ResilientPolicy implementation then circuitBreakerState defaults to null`() {
        val policy = object : ResilientPolicy {
            override val events get() = kotlinx.coroutines.flow.MutableSharedFlow<com.santimattius.resilient.telemetry.ResilientEvent>()
            override suspend fun <T> execute(block: suspend () -> T): T = block()
            override fun close() = Unit
        }

        assertNull(policy.circuitBreakerState)
    }
}
