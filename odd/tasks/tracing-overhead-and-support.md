# Issue #87: Tracing overhead and platform support
Base: `8490bdd`. Delivery: ask-on-risk; forecast under 200 authored lines.

## Specs
- S1: «eso ya lo valide, continuemos ocn los pendientes»

## Tasks
- T1 | S1 | Measure the JVM pipeline with no registered lifecycle against the pre-hook revision; report bounds | Solver + inline, verified | Work-unit commit containing L2
- T2 | S1 | Document platform adapters and OpenTelemetry metrics vs. operation tracing | Inline, verified | `7064e8f`

## Log
- L1: eso ya lo valide, continuemos ocn los pendientes
- The prior recap identifies the two pending items: disabled tracing overhead and platform/OpenTelemetry documentation. No new iOS run is required.
- The read-only map found identical benchmark sources and a pre-hook baseline at `4744315696a007f3e3b3881ab22491061ed94093`. Runtime changes remain between revisions; this A/B can establish a revision delta, not isolate the cost of the null check.
- T1: the first read-only verifier could not satisfy both its required probe runner and standalone Gradle wrapper rules; no Gradle runs or workflow were created. The Solver worker was launched in a supported non-verifier role; pinned inputs are `build/odd-tracing-overhead-baseline` and `build/odd-tracing-overhead-candidate`.
- T2: structural readback checked both documentation anchors, five matrix rows, and whitespace. No executable change. Native assessment: passive (`non_executable_only`), review not due (`passive`).
- T1: four managed JVM runs exited 0; the first report per revision was overwritten and the wrapper cleaned its own logs on finish. The last report per revision was copied to `/tmp/resilient-tracing-jmh.og6qDv/` before relaunching only the two missing samples under Solver task `mxnv3wo5-4-erle`. Archive each new report before the next run.

### L2 — JVM benchmark results

Run `./gradlew :benchmark:jvmBenchmark` with the same JDK and unchanged benchmark sources in separate worktrees pinned to baseline `4744315` and candidate `8490bdd`. Archive each generated `jvm.json` immediately; repeated invocations can overwrite earlier reports. Neither pipeline registers `lifecycle(...)` or depends on `resilient-tracing`.

Recorded environment: Apple M5 Pro, macOS 27.2.1, Temurin 21.0.12.1; JMH average time, one thread and one fork per invocation, five 1-second warmups and ten 1-second measurements. Scores are JMH score ± reported error, in µs/op. The delta is candidate minus baseline as a percentage of baseline.

| Sample pair | Pipeline | Baseline | Candidate | Delta |
|---|---|---:|---:|---:|
| Retained | Legacy | 0.743975 ± 0.010746 | 0.763904 ± 0.011360 | +19.929 ns/op (+2.68%) |
| Retained | Typed | 0.747918 ± 0.005397 | 0.764385 ± 0.014185 | +16.467 ns/op (+2.20%) |
| Replacement | Legacy | 0.737134 ± 0.017502 | 0.778091 ± 0.007950 | +40.957 ns/op (+5.56%) |
| Replacement | Typed | 0.765428 ± 0.013515 | 0.792500 ± 0.020114 | +27.072 ns/op (+3.54%) |

The candidate was slower in both observed pairs. These ranges describe the two observed revision deltas, not a pooled uncertainty estimate or the cost of the lifecycle null check alone. The source revisions differ beyond that branch, and the replacement pair was collected in a later session. The benchmark includes `runBlocking` and exercises the successful timeout/retry/global-limiter pipeline, not coalescing, recording with an inactive backend, or non-JVM platforms.

All six managed `:benchmark:jvmBenchmark` invocations exited zero; two reports were overwritten. Both wrapper workflows finished and removed only wrapper-owned logs. The four archived `jvm.json` reports matched the table and contained ten raw samples per pipeline. Archives were kept in local scratch, not committed.
