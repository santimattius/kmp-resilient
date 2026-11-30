# Execution lifecycle observers

Install an optional `ExecutionLifecycle` with `lifecycle(observer)` in `resilient`,
`resilientFor`, or `resilienceTemplate` to observe composed execution boundaries.
Unlike `policy.events`, these synchronous hooks do not depend on a Flow collector.
Core does not depend on any tracing backend.

```kotlin
val policy = resilient(scope) {
    lifecycle(observer) // an ExecutionLifecycle implementation
    retry { maxAttempts = 3 }
}
```

## Caller outcomes

| Outcome | Meaning |
|---------|---------|
| `SUCCESS` | The composition returned normally, including a cache hit or successful fallback. |
| `CANCELLED` | Cancellation or a timeout escaped the execution boundary. |
| `FAILURE` | Another failure escaped the execution boundary. |

Each call entering the engine attempts `startCaller(context)`. A returned handle
receives exactly one `finish(outcome)` invocation, even if context installation or
composition preparation fails. An invocation that never enters the engine has no
observation. Exactly-once invocation does not guarantee external backend delivery.

`ExecutionObservationContext` carries the active opaque handle for nested calls;
core restores the previous context on return or failure. No thread-local span is
required. Observer callbacks receive no inputs, results, keys or operation exceptions.
The context supplied at start is for correlation only; observers must not retain or
export unrelated context elements.

## Observer responsibilities

- Callbacks must be fast, non-blocking, non-suspending and thread-safe.
- All callback exceptions, including an observer's `CancellationException`, are
  isolated from the operation. Operation cancellation and exceptions propagate unchanged.
- If start allocates resources and then throws, the observer owns their cleanup.
- Templates preserve the observer by reference, not by copying its mutable state.
  Each start must create an independent handle. The latest installation wins.
- Without an observer, execution follows the existing path without new observation
  handles or context elements. This is not a promise of literally zero measured overhead.

This API covers policies built through the composition engine, not arbitrary custom
or standalone policy implementations. Retry/attempt spans and platform exporters
are not provided by the core lifecycle API.
