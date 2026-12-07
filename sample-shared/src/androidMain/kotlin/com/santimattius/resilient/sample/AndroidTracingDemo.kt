package com.santimattius.resilient.sample

import android.content.Context
import androidx.tracing.wire.TraceDriver
import androidx.tracing.wire.TraceSink
import com.santimattius.resilient.tracing.AndroidXTracingBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.buffer
import okio.sink
import java.io.File

class AndroidTracingDemoResult(
    val completedCalls: Int,
    val workExecutions: Int,
    val tracePath: String,
)

private val traceMutex = Mutex()

suspend fun runAndroidTracingDemo(context: Context): AndroidTracingDemoResult =
    withContext(Dispatchers.IO) {
        traceMutex.withLock {
            val appContext = context.applicationContext
            val file = File(appContext.cacheDir, "resilient-trace.perfetto-trace")
            try {
                // Truncate before constructing the driver, even if it never opens its sink.
                file.outputStream().close()
                val sink = TraceSink(sequenceId = 1, sinkProvider = { file.sink().buffer() })
                val driver = TraceDriver(context = appContext, sink = sink, isCategoryEnabled = { it == "resilient" })
                val result = try {
                    runTracingDemo(AndroidXTracingBackend(driver.tracer))
                } finally {
                    driver.close()
                }
                AndroidTracingDemoResult(result.completedCalls, result.workExecutions, file.absolutePath)
            } catch (failure: Throwable) {
                try {
                    file.outputStream().close()
                } catch (cleanup: Exception) {
                    failure.addSuppressed(cleanup)
                }
                throw failure
            }
        }
    }
