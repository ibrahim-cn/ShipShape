# ShipShape development checkpoint

- **Current phase:** 2 — verification passed; publication gate in progress.
- **Active branch / worktree:** `test/final-regression` / `shipshape-final-regression`.
- **Last verified published main at entry:** `9dbd9da80ce267208eb09855ed95b96c174c7e2f` (520 tests, 40 suites).
- **Completed:** Hardening 01–05 are published. Phase 1 passed 520 tests. Phase 2 passed 111 focused tests and 521 tests across 41 suites in Java 17 clean verification.
- **Acceptance:** Local deterministic coverage of all nine existing analysis modules, Hardening 01–05 controls, stable API payloads, accurate inventory and incomplete coverage, redacted findings, and verified fast-forward publication.
- **Evidence:** [Hardening 05](../evidence/hardening-05/) and [consolidated validation](../evidence/final-regression/).
- **Limitations:** Static checks do not verify runtime behavior. NFR-02 and NFR-03 are PARTIAL. Live AWS deployment is `BLOCKED_PENDING_APPROVAL`.
- **Unresolved blockers:** None at entry from repository, branch, or preservation checks.
- **Next action:** Publish the consolidated regression test and evidence, verify the fast-forward, then implement Task 10.

## Pending phases

3. Task 10 — static CI/CD analysis.
4. Task 11 — verified dependency advisory analysis.
5. Readiness dashboard and result exploration.
6. Explainable readiness score with separate coverage.
7. JSON report export; PDF optional.
8. Secure ZIP intake; public GitHub intake optional.
9. Containerized deployment.
10. GitHub Actions verification.
11. AWS deployment preparation and approval packet.
12. Final system validation.
13. Documentation and academic portfolio.

Recovery: start from the active worktree and current Git status. Compare the entry SHA with live `main`, use the latest verified artifacts, and preserve the 12 original worktrees and all 92 expanded Task 5 paths, modes and hashes.
