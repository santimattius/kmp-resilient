package com.santimattius.kmp

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.santimattius.resilient.sample.runAndroidTracingDemo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun TracingDemoScreen() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Ready") }
    Button(onClick = {
        running = true
        status = "Running"
        scope.launch {
            try {
                val result = runAndroidTracingDemo(context)
                status = "Done: completed calls ${result.completedCalls}, work executions ${result.workExecutions}\nTrace: ${result.tracePath}"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = "Error: ${error.message ?: "unknown error"}"
            } finally {
                running = false
            }
        }
    }, enabled = !running) {
        Text("Run tracing demo")
    }
    Text(status)
}
