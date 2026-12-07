# Shared sample scenarios

`sample-shared` is an internal Kotlin Multiplatform module for the example apps. Put reusable scenarios in `commonMain` and their tests in `commonTest`. Keep screens and platform tracing setup outside the common scenario. The Android app still has its original policy and Ktor examples. A future browser app can reuse the scenario; there is no web screen yet.

## Trace two calls that share one execution

The same scenario runs in both apps. It waits for both callers to join before releasing one shared operation. A successful run reports **2 completed calls and 1 work execution**.

- **Android:** Open the **Tracing** tab and tap **Run tracing demo**. The app writes `resilient-trace.perfetto-trace` to its private cache. For the default debug application ID, copy it with `adb exec-out run-as com.santimattius.kmp.android cat cache/resilient-trace.perfetto-trace > resilient-trace.perfetto-trace`. Open the file in [Perfetto](https://ui.perfetto.dev). The AndroidX backend writes start, end, and link events in category `resilient`, not duration bars.
- **iOS:** Run the `iosApp` scheme and tap **Run tracing demo** while recording with Instruments' `os_signpost` instrument. Filter to subsystem `io.github.santimattius.resilient.tracing` and category `PointsOfInterest`. Expect two caller intervals, one shared-work interval, and two link events. The Debug app accepts `--run-tracing-demo` to run once at launch for a headless capture.

Run the common tests with `./gradlew :sample-shared:jsNodeTest :sample-shared:iosSimulatorArm64Test`. Those tests check coalescing and the case where recording cannot start; they do not verify a platform trace.
