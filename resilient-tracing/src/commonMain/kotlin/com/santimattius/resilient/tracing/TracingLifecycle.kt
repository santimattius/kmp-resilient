package com.santimattius.resilient.tracing

import com.santimattius.resilient.telemetry.CallerObservation
import com.santimattius.resilient.telemetry.ExecutionLifecycle
import com.santimattius.resilient.telemetry.ExecutionObservationContext
import com.santimattius.resilient.telemetry.ExecutionOutcome
import com.santimattius.resilient.telemetry.WorkObservation
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** An opaque reference owned by the backend instance which created it. */
interface TraceReference

/** Fixed span categories; adapters choose their corresponding fixed names. */
enum class TraceKind { CALLER, SHARED_WORK }

/** Fast, thread-safe and non-blocking backend callbacks. Sampling is an adapter concern. */
interface TraceBackend {
    /** Starts a span. The parent, if present, belongs to this same backend instance. */
    fun start(
        kind: TraceKind,
        parent: TraceReference?,
    ): TraceSpan
}

/** A backend span. Its reference must remain valid for linking after [end]. */
interface TraceSpan {
    val reference: TraceReference

    fun link(target: TraceReference)

    fun end(outcome: ExecutionOutcome)
}

/** Explicit parent for executions using exactly [backend]; it takes precedence over nested context. */
class TraceParent(
    internal val backend: TraceBackend,
    internal val reference: TraceReference,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TraceParent>
}

/** Bridges core observations to an optional backend without exporting operation data. */
class TracingLifecycle(
    private val backend: TraceBackend,
) : ExecutionLifecycle {
    private interface Owned {
        val owner: TraceBackend
        val reference: TraceReference
    }

    private class Caller(
        override val owner: TraceBackend,
        private val span: TraceSpan,
        override val reference: TraceReference,
    ) : CallerObservation,
        Owned {
        override fun joined(work: WorkObservation) {
            if (work is Owned && work.owner === owner) span.link(work.reference)
        }

        override fun finish(outcome: ExecutionOutcome) = span.end(outcome)
    }

    private class Work(
        override val owner: TraceBackend,
        private val span: TraceSpan,
        override val reference: TraceReference,
    ) : WorkObservation,
        Owned {
        override fun finish(outcome: ExecutionOutcome) = span.end(outcome)
    }

    override fun startCaller(context: CoroutineContext): CallerObservation {
        val explicit = context[TraceParent]?.takeIf { it.backend === backend }?.reference
        val nested =
            (context[ExecutionObservationContext]?.observation as? Owned)
                ?.takeIf { it.owner === backend }
                ?.reference
        val (span, reference) = start(TraceKind.CALLER, explicit ?: nested)
        return Caller(backend, span, reference)
    }

    override fun startSharedWork(): WorkObservation {
        val (span, reference) = start(TraceKind.SHARED_WORK, null)
        return Work(backend, span, reference)
    }

    private fun start(
        kind: TraceKind,
        parent: TraceReference?,
    ): Pair<TraceSpan, TraceReference> {
        val span = backend.start(kind, parent)
        val reference =
            try {
                span.reference
            } catch (error: Throwable) {
                try {
                    span.end(ExecutionOutcome.FAILURE)
                } catch (_: Throwable) {
                    // Cleanup must not mask the original backend failure.
                }
                throw error
            }
        return span to reference
    }
}
