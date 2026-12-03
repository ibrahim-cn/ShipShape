# Hardening 03 — Analyzer isolation verification

Baseline: published `main` at `c8962849c5ccf5a20bb53b99ebb8169aaae97efa` (397 backend tests, 37 suites).

## Confirmed baseline behavior

- The pipeline caught exceptions from `analyze()` but ran the inventory callback outside that boundary. In the before-fix regression, a synthetic callback `BadRequestException` escaped and prevented the next module from running. That exception type is eligible for the API's bad-request message handler. No real uploaded secret was used in the probe.
- The before-fix empty-output regression reported module `NOT_CHECKED` without including it in `incompleteModules`. The original orchestration invoked analyzers synchronously without deadlines. Hardening 02 already capped concurrent multipart requests.
- Before-fix run: 2 tests, 1 assertion failure and 1 escaped exception. Both regressions pass after isolation.
- Final review confirmed two boundary defects. The inventory callback could start after the analyzer deadline had expired, and the shallow `List.copyOf` let that callback mutate the `Finding` objects that were later published. Both new regressions failed before correction: 2 tests, 2 assertion failures. The service now checks the deadline immediately before the callback and deep-copies findings at the analyzer boundary and again for the callback view.

## Verification results

| Check | Actual result |
|---|---|
| Final focused suite | 3 runs, 53 passed each, 0 failures/errors/skips |
| Final-review regressions before fix | 2 tests, 2 assertion failures (late callback dispatch; published status mutated to `BOGUS`) |
| Java 17.0.12 `mvn -B -ntp clean verify` | 410 passed across 39 suites; 0 failures/errors/skips; packaged Spring Boot JAR verified with the changed service, lease, and admission classes |
| Controlled project deadline | 404 ms observed for a 400 ms analyzer-phase project budget; no later module dispatched |
| Live multipart regression | Retained upload admission after a timeout response and servlet cleanup until the worker exited; concurrent upload returned 503; health remained available; later upload accepted after worker exit. A separate response isolated and sanitized an inventory failure. |
| `npm ci` and `npm run build` | Production bundle built successfully |
| Production-bundle browser check | Real loopback API upload rendered eight module summaries and incomplete coverage. Intercepted timeout and 503 fixtures rendered the expected coverage/error states and cleared loading, with no page errors. Owned servers were stopped. |

## Limits and scope

- Default per-instance limits: two admitted uploads, four analyzer workers, a four-entry queue, 2,000 ms per module including queue time, and 10,000 ms for project analysis after input materialization. Both callbacks share one module deadline, and the inventory callback starts only while budget remains. Analyzer findings are deep-copied at the boundary, and the callback receives an isolated copy, so it cannot mutate published results. Results are merged in declared order; late or failed jobs do not contribute partial findings or inventory.
- An interrupt is cooperative. A non-cooperative analyzer can retain a worker and the upload permit until it exits. Request deadlines bound the wait for analysis, excluding inbound upload parsing, input materialization, and response serialization. Saturated or skipped work is reported explicitly.
- **NFR-02 and NFR-03 remain PARTIAL.** This change does not establish production egress, load, or timeout behavior.
