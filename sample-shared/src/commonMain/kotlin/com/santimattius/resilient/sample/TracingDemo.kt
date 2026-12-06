package com.santimattius.resilient.sample

import com.santimattius.resilient.composition.asResilientScope
import com.santimattius.resilient.composition.resilient
import com.santimattius.resilient.telemetry.ExecutionOutcome
import com.santimattius.resilient.tracing.TraceBackend
import com.santimattius.resilient.tracing.TraceKind
import com.santimattius.resilient.tracing.TraceReference
import com.santimattius.resilient.tracing.TraceSpan
import com.santimattius.resilient.tracing.TracingLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeout

class TracingDemoResult internal constructor(val completedCalls: Int, val workExecutions: Int)

internal suspend fun runTracingDemo(backend: TraceBackend): TracingDemoResult = withTimeout(5_000) {
    val callerCount = 2
    val joined = Channel<Unit>(callerCount)
    val finishWork = CompletableDeferred<Unit>()
    val executions = MutableStateFlow(0)
    val scope = asResilientScope()
    try {
        val observedBackend = object : TraceBackend {
            override fun start(kind: TraceKind, parent: TraceReference?): TraceSpan {
                val span = try {
                    backend.start(kind, parent)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The demo's join signal must work even when recording cannot start.
                    UnrecordedSpan
                }
                if (kind != TraceKind.CALLER) return span
                return object : TraceSpan by span {
                    override fun link(target: TraceReference) {
                        try {
                            span.link(target)
                        } finally {
                            joined.trySend(Unit)
                        }
                    }
                }
            }
        }
        val policy = resilient(scope) {
            lifecycle(TracingLifecycle(observedBackend))
            coalesce { key = "sample-tracing" }
        }
        val callers = List(callerCount) {
            async {
                policy.execute {
                    executions.update { it + 1 }
                    finishWork.await()
                    // Keep the overlap visible in the platform trace. Joining does not rely on a timer.
                    delay(250)
                }
            }
        }
        repeat(callerCount) { joined.receive() }
        finishWork.complete(Unit)
        TracingDemoResult(callers.awaitAll().size, executions.value)
    } finally {
        scope.close()
        joined.cancel()
    }
}

private object UnrecordedSpan : TraceSpan, TraceReference {
    override val reference: TraceReference get() = this
    override fun link(target: TraceReference) = Unit
    override fun end(outcome: ExecutionOutcome) = Unit
}
