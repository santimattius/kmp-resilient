# Contributing to Resilient

Thank you for your interest in contributing to **Resilient**, a Kotlin Multiplatform library for resilience patterns. This document explains how to get started and what we expect from contributions.

## Code of Conduct

This project follows the [Contributor Covenant Code of Conduct](CODE_OF_CONDUCT.md). By participating, you agree to uphold these standards.

## How to Contribute

1. **Check existing issues** — Search [open issues](https://github.com/santimattius/kmp-resilient/issues) before opening a new one.
2. **Open an issue** — Use the bug report or feature request templates to describe the problem or proposal.
3. **Fork and branch** — Create a feature branch from `main` (e.g. `feat/retry-jitter`, `fix/circuit-breaker-race`).
4. **Make your changes** — Keep the scope focused; follow existing code style and conventions.
5. **Add or update tests** — Changes to `shared` should include tests in `shared/src/commonTest`. Use `kotlinx-coroutines-test` with `runTest` and virtual time.
6. **Run checks locally** — Ensure the build passes before opening a PR.
7. **Open a pull request** — Fill in the PR template and link the related issue.

## Development Setup

### Requirements

- JDK 21+
- Android SDK (for the sample `androidApp` module)
- Xcode (optional, for iOS targets)

### Build and Test

```bash
# Run shared and tracing checks (same as CI)
./gradlew :shared:check :resilient-tracing:check

# Run tracing JVM tests
./gradlew :resilient-tracing:jvmTest

# Run tests only
./gradlew :shared:allTests

# Build the sample Android app
./gradlew :androidApp:assembleDebug
```

CI runs `./gradlew :shared:check :resilient-tracing:check` on pushes to `main`
and pull requests targeting `main`. During the optional tracing review chain, PRs
also run CI when their base is `feat/tracing-integration`,
`feat/tracing-lifecycle`, or `feat/tracing-coalescing`. Pushes to feature branches
alone do not trigger this workflow. Earlier chain stages retain their existing
shared-module checks until the tracing module is introduced.

### Benchmark smoke checks

Run these from the repository root with JDK 21 and Node installed. The final command requires an Apple Silicon Mac with Xcode tools. The repository path must not contain spaces: the generated Node runner splits its config argument on spaces. Keep the generated npm package tree in place.

```bash
./gradlew :benchmark:compileKotlinJs
./gradlew :benchmark:jsNodeTest
BENCHMARK_REQUIRE_INSTALLED=1 node --test benchmark/scripts.test.cjs
boundary="benchmark/build/js-smoke-boundary-$(date +%s)-$$.json"
node benchmark/verify-js-report.cjs begin "$boundary"
./gradlew :benchmark:jsSmokeBenchmark --rerun-tasks
node benchmark/verify-js-report.cjs verify "$boundary"
node benchmark/verify-js-failure.cjs "$boundary"
./gradlew :benchmark:jvmSmokeBenchmark
./gradlew :benchmark:compileKotlinMacosArm64
```

Each command must exit zero; stop if one fails. Start a new boundary for each smoke invocation. The smoke task exports its actual Node executable, npm working directory, runner, preload and config after successful execution; the checker rejects stale reports or invocation metadata. The failure harness directly replays that runner with a separate config/report, requires the intentional rejection marker and a nonzero subprocess exit, and kills its owned process group after five minutes.

The report checker requires every suite, method and parameter and expects the JS JSON report to use the JMH-style `benchmark`, `params`, and `primaryMetric.score` fields. Check this assumption against the generated JS report if it rejects a successful smoke run.

For issue #79's **pre-fix baseline**, run `./gradlew :benchmark:compileKotlinJs` against the original unmodified base and record the exit code and concise errors. Running it on a modified tree is not a baseline.

The smoke configuration uses one warmup: on JS, kotlinx-benchmark maps this value to benchmark.js `initCount`, which must be positive for deferred benchmarks to progress. This also adds one JVM smoke warmup iteration.

JS entries include Promise and event-loop scheduling overhead. The open-breaker benchmark also awaits preparation on first use; compare JS numbers within JS, not directly with blocking JVM/macOS numbers. JS contention represents interleaved event-loop coroutines, not multithreaded CPU contention.

## Project Structure

| Module | Purpose |
|--------|---------|
| `shared` | Core library — resilience policies, composition DSL, telemetry |
| `resilient-test` | Test utilities (`FaultInjector`, `PolicyBuilders`, `TestResilientScope`) |
| `resilient-tracing` | Optional operation tracing context and backend SPI |
| `sample-shared` | Internal, unpublished Kotlin Multiplatform scenarios used by the Android and iOS sample apps |
| `androidApp` | Compose sample app demonstrating usage |
| `iosApp` | SwiftUI sample app (optional for library changes) |
| `docs/patterns/` | In-depth pattern documentation |

## Coding Guidelines

- **Kotlin style**: Official Kotlin style (`kotlin.code.style=official`).
- **Coroutines**: Follow structured concurrency — no `GlobalScope`, handle `CancellationException` correctly, use appropriate dispatchers. See the [Kotlin Coroutines documentation](https://kotlinlang.org/docs/coroutines-overview.html).
- **API design**: Prefer backward-compatible changes. Breaking API changes require a major version bump and a note in [CHANGELOG.md](CHANGELOG.md).
- **Documentation**: Update README or `docs/patterns/` when adding or changing public API behavior.
- **Changelog**: Add user-facing changes under `[Unreleased]` in [CHANGELOG.md](CHANGELOG.md) following [Keep a Changelog](https://keepachangelog.com/).

## Pull Request Expectations

- One logical change per PR when possible.
- Include tests for bug fixes and new behavior.
- Update documentation when the public API or usage patterns change.
- Ensure CI is green before requesting review.
- Be responsive to review feedback.

## Reporting Security Issues

Please do **not** open a public issue for security vulnerabilities. See [SECURITY.md](SECURITY.md) for responsible disclosure instructions.

## Questions

Open a [GitHub Discussion](https://github.com/santimattius/kmp-resilient/discussions) or an issue if you are unsure whether a change fits the project scope.
