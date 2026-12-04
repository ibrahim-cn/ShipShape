# Task 11 — Bounded OSV dependency advisory lookup

[API and privacy contract](../../api/api-design.md#dependency-advisory-lookup-vulnerabilities) · [OSV batch API](https://google.github.io/osv.dev/post-v1-querybatch/)

The adapter uses the genuine OSV batch protocol. Verification uses clearly synthetic mocked responses for known matches, empty matches, invalid envelopes, duplicates, pagination, rate limits, response bounds, cancellation, and retained admission. The deployed defaults yield explicit `NOT_CHECKED` coverage and make no outbound request. The packaged browser check exercises those defaults. No live package queries, deployment security or service availability claims are inferred from these checks.

- [Verification](verification.txt): 127 focused tests and 551 tests across 46 suites in Java 17 clean verification, with no failures, errors, or skips. Packaged JAR and frontend build passed.
- [Packaged API and browser](api-browser.json): one real HTTP request and one production-bundle workflow passed with outbound lookup disabled; no browser errors. The MockMvc integration test separately verifies serialization of mocked advisory provenance.
- Website pinning, TLS, deadlines, analyzer isolation, and dependency parser tests passed. Preservation and `git diff --check` passed.
