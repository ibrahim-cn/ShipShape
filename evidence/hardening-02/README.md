# Hardening 02 verification — 2026-12-03

Baseline: `66d0d77840965d6732b98c32bb6c31ab79bb22ba`. Verification used the isolated `fix/timeout-resource-limits` worktree, Java 17.0.12, Maven 3.9.14, Node.js 25.8.1, and npm 11.11.0.

## Shutdown regression

The original controlled probe observed HTTP 400 `Request exceeded total deadline` at 12 ms with a 10,000 ms budget. The permanent regression `WebsiteCheckDeadlineTest#shutdownStaysUnavailableWhenSocketClosureLetsTheWorkerFailFirst` reproduced the deadline exception before the fix (1 test, 1 failure). After the fix it verified HTTP 503 and `{"error":"Website check service unavailable"}` for the same ordering.

Shutdown denies new work and records cancellation before closing sockets or interrupting active workers. The first recorded reason wins, and a budget already elapsed when the first cancellation is recorded counts as a deadline. Controlled regressions cover exceptional completion during shutdown, shutdown during DNS and a simulated TCP connect, local TLS and HTTP header stalls, both deadline/shutdown orderings, repeated shutdown, and peer socket closure.

## Results

| Check | Actual result |
|---|---|
| Focused repeats (`WebsiteCheckDeadlineTest`, `WebsiteTransportLimitsTest`, `ResourceAdmissionIntegrationTest`, `PinnedWebsiteHttpTransportTest`) | 3 runs, each 28 passed, 0 failures/errors/skips |
| `mvn -B -ntp clean verify` | 397 passed across 37 Surefire suites, 0 failures/errors/skips; packaged Spring Boot JAR verified |
| `npm ci` and `npm run build` | Passed; Vite production bundle generated |
| Production-bundle browser checks | Intercepted website timeout 400, website shutdown 503, and project capacity 503 displayed their expected errors and cleared loading; zero page errors |

The final clean run observed blocked DNS at 505 ms (500 ms budget), a redirect chain at 705 ms (700 ms budget), progressing headers at 506 ms (500 ms budget), stalled headers at 501 ms (500 ms budget), and stalled TLS at 203 ms (200 ms phase timeout). The headers-only response returned in 1 ms while its fixture withheld the body. These are local fixture measurements. Embedded-server tests verified independent admission, health availability, structured saturation responses, and temporary multipart cleanup after rejection and failure.

## Scope and remaining limitations

- Defaults are four active website checks without a waiting queue and two concurrent multipart requests. The independent limits bound simultaneous outbound work and upload/analysis work on a small instance. Both are configurable.
- Native DNS can retain its worker slot after timeout until the lookup exits. Multipart admission bounds concurrent work; analyzers do not have individual deadlines.
- **NFR-02 and NFR-03 remain PARTIAL.** Controlled regressions preserve destination pinning, redirect validation, TLS verification, and SNI, and verify the timeout and shutdown outcomes. Production egress, load, and timeout behavior were not measured.
