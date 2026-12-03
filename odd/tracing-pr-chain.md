# Optional operation tracing review chain

Refs #87. This draft tracker is documentation-only until the dependent PRs are
reviewed and integrated. Do not merge this tracker before the complete chain.

## Review order

| Stage | Branch | Base | Scope |
|---|---|---|---|
| Tracker | `feat/tracing-integration` | `main` | Integration and review plan |
| 1 | `feat/tracing-lifecycle` | `feat/tracing-integration` | Neutral lifecycle, caller boundaries, tests and docs |
| 2 | `feat/tracing-coalescing` | `feat/tracing-lifecycle` | Independent shared work, caller links, concurrency tests |
| 3 | `feat/tracing-module` | `feat/tracing-coalescing` | Optional tracing backend SPI, correlation, KMP build integration |

Each child is reviewed against its immediate parent. Integrate children in order;
merging this documentation-only tracker alone does not deliver tracing.

## Verification and limits

- Complete implementation: ordinary shared/tracing checks and aggregate ABI passed
  on JVM, JS Node/browser, Android host, macOS ARM64 and iOS simulator ARM64.
- Forty existing public-policy cases matched the original baseline.
- Five pre-existing core tests remain ignored per target; tracing tests have no skips.
- Independent static reviews found no concrete defects. Independent execution is
  blocked by its preparer before any probes; it has not passed. Keep PRs draft.
- Lifecycle and coalescing slices exceed the advisory 400-line review budget.
  Preserve their tests/docs; coalescing includes known formatter-only churn.
- Platform adapters and retry/attempt spans are deferred; this chain does not close #87.
