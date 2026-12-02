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

## Coalesced work

When coalescing is configured, one independently owned work observation represents each
in-flight operation. Every participating caller, including the creator, is linked to that
work. Cancelling a caller does not cancel the shared work; its outcome describes the work
itself, not any individual caller. Closing the owning `ResilientScope` cancels the work,
including work that has not started, and its returned handle is finished once.

The shared coroutine carries only `ExecutionObservationContext(work)` for correlation;
it does not inherit the caller's Job, dispatcher, deadline, or other context. Nested
policies can use that work as their parent. A link can arrive after work has finished;
observers must keep work handles usable for linking. A caller selected before work is
published is linked even if it is cancelled while awaiting publication; its cancellation
still propagates without cancelling the work. A new call selected after work has completed
starts a new operation rather than reusing its result. If work start throws, a no-op work
handle is used so successful caller starts can still receive their link. Callback failure
never affects the operation, and callbacks are not invoked under the coalescing mutex.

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
