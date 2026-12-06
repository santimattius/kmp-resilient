package com.santimattius.resilient.sample

import com.santimattius.resilient.tracing.SignpostTraceBackend

class IosTracingDemo {
    @Throws(Exception::class)
    suspend fun run(): TracingDemoResult = runTracingDemo(SignpostTraceBackend())
}
