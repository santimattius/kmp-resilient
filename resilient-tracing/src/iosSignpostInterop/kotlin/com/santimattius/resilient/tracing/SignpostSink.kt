package com.santimattius.resilient.tracing

import com.santimattius.resilient.telemetry.ExecutionOutcome
import com.santimattius.resilient.tracing.signpost.*
import kotlinx.cinterop.ExperimentalForeignApi

@OptIn(ExperimentalForeignApi::class)
private object NativeSignpostSink : SignpostSink {
    private val log = resilient_signpost_log()

    override fun isEnabled(): Boolean = resilient_signpost_enabled(log)

    override fun begin(kind: TraceKind, parent: ULong?): ULong =
        resilient_signpost_begin(log, kind == TraceKind.CALLER, parent ?: 0uL)

    override fun end(kind: TraceKind, id: ULong, outcome: ExecutionOutcome) {
        resilient_signpost_end(log, kind == TraceKind.CALLER, id, outcome.name)
    }

    override fun link(caller: ULong, work: ULong) {
        resilient_signpost_link(log, caller, work)
    }
}

internal actual fun signpostSink(): SignpostSink = NativeSignpostSink
