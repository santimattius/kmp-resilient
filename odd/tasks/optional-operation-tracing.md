# Optional operation tracing (#87)
Implement the accepted neutral lifecycle and optional tracing-module design.
Platform adapters and retry/attempt spans are outside this work unit.

## Specs
S1. User: "Es importante que sea extensible es decir un modulo de tracing que contenga la logica de tracing. Y concuerdo con tu respuesta ambos". Both means caller observations and independent coalesced-work observations linked together, as agreed in the preceding design.
S2. Accepted architecture: "Core: hooks opcionales de inicio, enlace y finalización; sin conocer spans ni backends." and "`resilient-tracing`: correlación, contexto de coroutines y API extensible de backend."
S3. Accepted semantics: "Un span por llamada y otro independiente por trabajo compartido."; "Cada llamada enlaza al trabajo compartido, incluida la que lo crea."; "Cancelar una llamada no cancela ese trabajo."; "Resultados: `SUCCESS`, `CANCELLED` y `FAILURE`. Cache y fallback exitosos cuentan como éxito."
S4. Accepted guarantees: "Finalización única, incluso si el trabajo se cancela antes de arrancar."; "Errores del observador no alteran la operación."; "Sin exportar argumentos, resultados, claves ni excepciones."; "Sin copiar el `Job`, dispatcher o deadline del caller."
S5. Accepted implementation constraint: "La implementación deberá coordinar su inicio fuera del lock para evitar ejecutar callbacks allí." Existing disabled behavior must remain unchanged; exactly-once refers to lifecycle invocation, not reliable external delivery. Retry/attempt spans and platform adapters are deferred.
S6. Authorization: "bien continuemos" following "El siguiente paso es autorizar la implementación de este contrato con pruebas de cancelación, carreras y aislamiento."

## Tasks
T1 [S2,S3,S4,S5,S6] in_progress — inline: neutral core lifecycle, builder installation and caller execution tests/docs. Risk: item 3 (shared engine/builders). Commit: pending.
T2 [S1,S3,S4,S5,S6] pending — inline: independent coalesced observation coordination, links and cancellation/race tests/docs. Risk: item 4 (coalescing concurrency), item 3 (shared coalescing). Commit: pending.
T3 [S1,S2,S3,S4,S6] pending — inline: optional resilient-tracing KMP module, backend SPI/context and tests/docs. Risk: item 5 (module build/publishing configuration). Commit: pending.
T4 [S1-S6] pending — independent verification and applicable cross-target/aggregate checks; evidence and closure. Commit: pending.

## Log
L1. Original resumed request: "vamos a continuar con los pendientes".
L2. Earlier user constraint: "Es importante que sea extensible es decir un modulo de tracing que contenga la logica de tracing. Y concuerdo con tu respuesta ambos".
L3. User selected "#87: finalizar el diseño (recomendado)". Design completed read-only and accepted by "bien continuemos" after explicit implementation next-step proposal.
L4. Baseline HEAD 4744315; new feature branch feat/optional-operation-tracing. Preexisting human changes: shared/src/commonMain/kotlin/com/santimattius/resilient/circuitbreaker/DefaultCircuitBreaker.kt, untracked gradle/gradle-daemon-jvm.properties, odd/. Do not overwrite/stage unrelated paths.
L5. Scope: lifecycle contract + optional tracing module; no actual platform backend adapters. Naming sketches are proposals until compiled/tested. Parent read Kotlin API/concurrency skills and focused multiplatform/structured-concurrency references. Explorer skill reads were guard-blocked; no repeated attempts.
L6. Verification: test-first RED then GREEN for deterministic rules; fake lifecycle/backend tests through policy public APIs, isolated in-memory state. Preserve existing typed/untyped, deadline, cache/fallback, coalescing behavior. Run applicable shared-code differential scenarios using temporary base checkout; do not commit history-dependent tests. Independent verifier required for named risk items. RDD off; no native review.
L7. Delivery strategy ask-on-risk; forecast ~900-1400 authored changed lines across three coherent local commits (caller lifecycle; coalescing integration; tracing module). Boundaries T1/T2/T3 keep tests/docs with behavior, advisory ~400 lines each without code golfing. Publishing not authorized. Actual counts pending.
L8. T1 RED observed: wrapper workflow 6a4217a6954c193c454f1036a58c6715 run1, :shared:jvmTest --tests '*ExecutionLifecycleTest', exit1 unresolved lifecycle SPI (expected). Parent then added neutral lifecycle definitions. Wrapper finish succeeded, removing its owned logs. Worker mx3w4clh-3-su20 returned blocked before edits because skill paths were guard-blocked. Continued as mx3w5era-4-jrzy with parent-provided applicable skill guidance, no repeated denied reads; owns remaining T1 integration/tests/docs/API dumps (context-backstop route), own wrapper workflow. Initial writer admission rejected prose in Allowed edit surfaces; repaired only by inserting Handoff heading, then admitted. Existing test suites mapped; no production behavior claims yet.
