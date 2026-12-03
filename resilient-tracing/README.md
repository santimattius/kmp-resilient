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

Import `com.santimattius.resilient.tracing.TracingLifecycle` and the composition DSL. The artifact provides the common SPI, not platform tracing adapters. Implement `TraceBackend` and `TraceSpan` in an adapter; choose fixed names for `TraceKind.CALLER` and `TraceKind.SHARED_WORK`. Callbacks must be fast, non-blocking and thread-safe; adapters may implement sampling. References are opaque and belong to the exact backend instance that created them. Keep each span reference usable for links even after its span ends.

One caller span surrounds each execution. Coalescing creates a separate root work span and links every caller, including its creator, to that work. Work may finish before a late link arrives. Outcomes are `SUCCESS`, `FAILURE` or `CANCELLED`; successful cache and fallback returns are successes. No inputs, results, keys or exceptions are provided to the SPI. Core isolates callback failures; a backend must clean up if `start` allocates and throws. If reading a returned span's reference fails, the module attempts to end it with `FAILURE`.

Nested calls automatically use a compatible active observation as parent. For externally created context use `withContext(TraceParent(backend, reference)) { policy.execute { ... } }`, providing a reference owned by that backend. A compatible explicit parent takes precedence over the active observation; references from other backend instances are ignored. Coroutine context is restored on exit, and no thread-local span, caller job, dispatcher or deadline is propagated into shared work. Cancelling a caller does not cancel its shared work.
