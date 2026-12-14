# Optional operation tracing

Add `io.github.santimattius.resilient:resilient-tracing` to your common dependencies and supply your own `TraceBackend`:

```kotlin
val tracing = TracingLifecycle(backend)
val policy = resilient(scope) {
    lifecycle(tracing)
    coalesce { key = "request" }
}
val result = policy.execute { fetch() }
```

Import `com.santimattius.resilient.tracing.TracingLifecycle` and the composition DSL. The artifact provides the common SPI, adapters for browser User Timing, Android/JVM AndroidX Tracing, and iOS Apple Instruments. For other backends, implement `TraceBackend` and `TraceSpan` in an adapter; choose fixed names for `TraceKind.CALLER` and `TraceKind.SHARED_WORK`. Callbacks must be fast, non-blocking and thread-safe; adapters may implement sampling. References are opaque and belong to the exact backend instance that created them. Keep each span reference usable for links even after its span ends.

One caller span surrounds each execution. Coalescing creates a separate root work span and links every caller, including its creator, to that work. Work may finish before a late link arrives. Outcomes are `SUCCESS`, `FAILURE` or `CANCELLED`; successful cache and fallback returns are successes. No inputs, results, keys or exceptions are provided to the SPI. Core isolates callback failures; a backend must clean up if `start` allocates and throws. If reading a returned span's reference fails, the module attempts to end it with `FAILURE`.

Nested calls automatically use a compatible active observation as parent. For externally created context use `withContext(TraceParent(backend, reference)) { policy.execute { ... } }`, providing a reference owned by that backend. A compatible explicit parent takes precedence over the active observation; references from other backend instances are ignored. Coroutine context is restored on exit, and no thread-local span, caller job, dispatcher or deadline is propagated into shared work. Cancelling a caller does not cancel its shared work.

## Platform support

| Target | Built-in recording backend |
|---|---|
| Android, JVM | `AndroidXTracingBackend` → Perfetto events |
| JS in a browser window with User Timing Level 3 | `BrowserUserTimingBackend` → Performance API measures and marks |
| JS in Node.js or workers | No built-in recording; the browser backend is a no-op |
| iOS ARM64 devices and iOS ARM64/x64 simulators | `SignpostTraceBackend` → Instruments signposts |
| macOS ARM64 | Common SPI only; supply your own `TraceBackend` |

The table describes the targets configured for `resilient-tracing`, not release availability. Operation tracing is separate from the experimental JVM-only [`resilient-otel` metrics bridge](../README.md#opentelemetry). That bridge increments counters from `ResilientEvent`; it does not provide a tracing backend, emit OpenTelemetry spans, or propagate distributed trace context.

To leave operation tracing off, omit `lifecycle(...)`. The engine then skips observation creation and trace-context installation. Installing a lifecycle with an inactive backend is not the same: lifecycle callbacks still run.

## Android and JVM: AndroidX Tracing

The application owns the tracer. The library never installs a global tracer and defaults to AndroidX's no-op stub tracer. Pass a real tracer to record events:

```kotlin
import androidx.tracing.wire.TraceDriver
import com.santimattius.resilient.tracing.AndroidXTracingBackend
import com.santimattius.resilient.tracing.TracingLifecycle

val driver = TraceDriver(sink = mySink) // app-owned; Android uses TraceDriver(context, sink, ...)
val backend = AndroidXTracingBackend(driver.tracer, maxActiveSpans = 256)
val policy = resilient(scope) { lifecycle(TracingLifecycle(backend)) }
```

`androidx.tracing:tracing:2.0.5` is an `api` dependency of the Android and JVM variants only; JS and Native artifacts do not depend on it. `tracing-wire` (the driver and sinks) stays in your application.

- AndroidX Tracing 2.0 sections are bound to one thread and cannot end out of order, but caller and shared-work spans cross threads. The adapter therefore writes zero-duration events in category `resilient`: `resilient.caller.start`/`.end`, `resilient.shared-work.start`/`.end` and `resilient.link`. Perfetto shows marks, not duration bars; the `.end` event carries `duration.ns` (wall-clock, including suspension).
- Events carry metadata `span.id`, `parent.id`, `link.id`, `outcome` (`SUCCESS`, `CANCELLED`, `FAILURE`) and a correlation ID. IDs are local to the backend instance. No coroutine context, input, result, key or exception is recorded.
- `maxActiveSpans` must be positive; at the limit new spans are dropped until capacity returns. A tracer failure never reaches the caller and disables that backend instance. The check `tracer.isCategoryEnabled("resilient")` runs before each event.
- Inspect the output by flushing the sink and opening the Perfetto trace in `ui.perfetto.dev`. AndroidX Tracing 2.x is in-process only. This is wall-clock tracing, not OpenTelemetry distributed tracing and not CPU profiling.

Run adapter tests with `./gradlew :resilient-tracing:jvmTest`.

## iOS: Apple Instruments

In `iosMain`, pass the backend to your policy like any other tracing adapter:

```kotlin
import com.santimattius.resilient.tracing.SignpostTraceBackend
import com.santimattius.resilient.tracing.TracingLifecycle

val backend = SignpostTraceBackend(maxActiveSpans = 256)
val policy = resilient(scope) { lifecycle(TracingLifecycle(backend)) }
```

Record with Instruments' `os_signpost` instrument and filter to subsystem `io.github.santimattius.resilient.tracing`, category `PointsOfInterest`. See `resilient.caller` and `resilient.shared-work` as wall-clock intervals, including time spent suspended. `resilient.link` is a separate event carrying the caller and work IDs, not a native graph edge. A caller's begin event carries its parent ID (`0` means no parent), and the end event carries the outcome. No operation data is recorded.

- The adapter is iOS-only. It drops new spans when signposts are unavailable or the active-span limit is reached. Completion is idempotent; intervals can overlap and finish in any order.
- When a simulator harness launches outside Instruments, signposts may be off. For a local test app, `OSLogPreferences` in its `Info.plist` can enable `Signpost-Enabled` under the subsystem and category above. No app-wide logging configuration is installed by the backend.
- Run deterministic backend tests with `./gradlew :resilient-tracing:iosSimulatorArm64Test`. A test run is not an Instruments capture.

## Browser User Timing

In browser JS code, use the same backend instance for policies whose traces should correlate:

```kotlin
import com.santimattius.resilient.tracing.BrowserUserTimingBackend
import com.santimattius.resilient.tracing.TracingLifecycle

val backend = BrowserUserTimingBackend(maxRetainedEntries = 256, maxActiveSpans = 256)
val policy = resilient(scope) { lifecycle(TracingLifecycle(backend)) }
```

The adapter records `performance.measure` intervals with category `caller` or `shared-work` and `detail` containing `id`, `kind`, `parentId` and `outcome`. Caller-to-work links are separate `performance.mark` entries with `detail.id` (source) and `detail.targetId`. IDs are local to the backend; entries have unique names beginning with `resilient:`. Links can refer to completed or evicted work. DevTools may show timings, but native graph arrows are not guaranteed; consumers can reconstruct correlations from `detail`.

- Numeric start/end timestamps support overlapping, non-LIFO intervals. Completion is idempotent. No coroutine context, input, result, key or exception is recorded.
- Both limits must be positive. At the active-span limit, new spans are dropped until capacity returns. A dropped span has no parent/link identity. Completed measures and link marks share the retention limit; oldest owned entries are removed by exact name before recording a new entry. Active spans do not create browser entries.
- Recording or cleanup failure disables that backend instance and attempts to clear its entries. Cleanup is best-effort when the browser API itself fails; the adapter never clears unrelated entries or continues growing the buffer after failure. Reuse references, not browser entries, for late links.
- Requires a browser window and User Timing Level 3 options/metadata. Unsupported environments degrade to no-op, including Node and workers. The class is present in the shared JS artifact, but those environments are not supported tracing destinations. A backend belongs to one window realm; do not pass it across workers.
- Any script in the page can read timing entries, including durations and correlation IDs. Retention can evict entries before an observer consumes them. There is no exporter, global registration, retry/circuit event tracing or profiler-parity promise.

Run adapter and bridge tests with `./gradlew :resilient-tracing:jsNodeTest`. Deterministic tests use an injected clock/recording port; the native binding test also exercises the runtime's real Performance API (with a temporary window shim under Node, not Node tracing support).

For a real-browser check, configure `jsBrowserTest` with Karma/ChromeHeadless and run the complete suite via `:resilient-tracing:jsBrowserTest` (without a class-only filter, which can select no JS test methods). A locally installed Chrome and a launcher configuration are required; the module does not configure a browser launcher by default. The binding test then uses Chrome's actual Performance API. No production shim or global tracer is installed.
