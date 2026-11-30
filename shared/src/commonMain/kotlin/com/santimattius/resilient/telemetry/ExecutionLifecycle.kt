package com.santimattius.resilient.telemetry

import kotlinx.coroutines.CancellationException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** The result seen at an execution boundary, without operation data or exception details. */
enum class ExecutionOutcome {
    /** Normal composed return, including successful cache and fallback responses. */
    SUCCESS,

    /** A cancellation (including timeout) escaped this boundary. */
    CANCELLED,

    /** A non-cancellation failure escaped this boundary. */
    FAILURE,
}

/**
 * Optional synchronous lifecycle observer for composed policies, independent of best-effort events.
 *
 * Implementations must be fast, non-blocking and thread-safe. Every callback is isolated: throwing,
 * including throwing a CancellationException, does not change the protected operation's behavior.
 * No inputs, results, keys or operation exceptions are passed to these callbacks.
 *
 * A start returning a handle is paired with one finish invocation, not guaranteed backend delivery.
 * A start that allocates resources and then throws must clean up those resources itself.
 * The same installation may be shared by templates and policies; handles must be per execution.
 */
interface ExecutionLifecycle {
    /** Reads correlation from [context]; do not retain/export its unrelated elements. */
    fun startCaller(context: CoroutineContext): CallerObservation

    /** Starts independently owned work, without inheriting caller context or cancellation. */
    fun startSharedWork(): WorkObservation
}

/** Opaque per-execution handle. Finish may run on any thread, including a cancelled coroutine. */
interface ExecutionObservation {
    /** Called once by the owning boundary, without suspension; delivery is implementation-defined. */
    fun finish(outcome: ExecutionOutcome)
}

/** One composed execute call. */
interface CallerObservation : ExecutionObservation {
    /** Links this caller to its selected work, which may already have finished. */
    fun joined(work: WorkObservation)
}

/** One independently owned coalesced execution; references must remain usable after finish. */
interface WorkObservation : ExecutionObservation

/**
 * Active observation for nested executions. Core installs only this element, never plugin-provided
 * Jobs, dispatchers or deadlines. Restored automatically when execution leaves the boundary.
 */
class ExecutionObservationContext(
    val observation: ExecutionObservation,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ExecutionObservationContext>
}

// These narrow catch boundaries deliberately isolate plugin exceptions, not operation failures.
internal inline fun <T> isolatedObservation(block: () -> T): T? =
    try {
        block()
    } catch (_: Throwable) {
        null
    }

internal fun Throwable?.executionOutcome(): ExecutionOutcome =
    when (this) {
        null -> ExecutionOutcome.SUCCESS
        is CancellationException -> ExecutionOutcome.CANCELLED
        else -> ExecutionOutcome.FAILURE
    }
