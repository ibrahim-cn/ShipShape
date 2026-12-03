# Consolidated regression and security validation

Baseline: published Hardening 05, `9dbd9da80ce267208eb09855ed95b96c174c7e2f`. This phase adds a cross-module regression test and does not change production code or the frontend.

| Coverage | Evidence |
|---|---|
| Website destinations, redirects and rebinding | `WebsiteCheckServiceTest` and `WebsiteCheckServiceMoreTest` exercise validation, pinned per-hop addresses and changed DNS answers using supplied resolver/transport fixtures. |
| Connection pinning and TLS | `PinnedWebsiteHttpTransportTest` and `WebsiteTransportLimitsTest` exercise loopback fixtures, SNI and hostname verification, untrusted certificates, bounded reads and socket closure. |
| Deadlines, cancellation, shutdown and admission | `WebsiteCheckDeadlineTest`, `ResourceAdmissionIntegrationTest` and `ProjectAnalyzerIsolation*Test` cover monotonic deadlines, bounded workers and multipart admission, late work, cancellation, and lease retention and release. |
| Eight project analyzers together | `CrossModuleRegressionIntegrationTest` submits the same multipart project twice and compares both JSON responses. It asserts all eight categories, full-response secret redaction, a scoped Compose parse error, unsupported binary inventory, and incomplete coverage. Existing module tests cover syntax, limits and aggregation. |
| API, packaged backend and browser | The suite exercises the existing HTTP contracts. The executable JAR was rebuilt; the [Hardening 05 packaged API and browser checks](../hardening-05/README.md) apply to the unchanged production tree. |

Java 17 focused run: **111 passed**. Java 17 clean verification: **521 passed in 41 suites**. No failures, errors or skips. See [actual test summaries](verification.txt). `git diff --check` and preservation checks passed.

All network fixtures were controlled locally or simulated. No production egress, live cloud access, capacity, or performance guarantees were verified. NFR-02 and NFR-03 remain **PARTIAL**.
