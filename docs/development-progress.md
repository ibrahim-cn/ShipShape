# ShipShape development checkpoint

- **Current phase:** 5 — dashboard verified; fast-forward publication gate.
- **Active branch / worktree:** `feature/readiness-dashboard` / `shipshape-dashboard`.
- **Last verified published main at entry:** `5175626d78ba1a02ebc9bb114b1e36b6180665d4` (551 tests, 46 suites).
- **Completed:** Phases 1–4 are published, including opt-in OSV lookup.
- **Acceptance:** Preserve API behavior, distinguish statuses and incomplete coverage, and verify search, filters, details, keyboard navigation and mobile layout in the production browser bundle.
- **Evidence:** [Task 11](../evidence/task-11/) and [dashboard](../evidence/readiness-dashboard/).
- **Limitations:** Static checks do not verify runtime behavior. NFR-02 and NFR-03 are PARTIAL. Live AWS deployment is `BLOCKED_PENDING_APPROVAL`.
- **Unresolved blockers:** None at entry from repository, branch, or preservation checks.
- **Next action:** Publish the verified dashboard (551 tests and production browser smoke), then start `feature/readiness-score` from live main.

## Pending phases

6. Explainable readiness score with separate coverage.
7. JSON report export; PDF optional.
8. Secure ZIP intake; public GitHub intake optional.
9. Containerized deployment.
10. GitHub Actions verification.
11. AWS deployment preparation and approval packet.
12. Final system validation.
13. Documentation and academic portfolio.

Recovery: start from the active worktree and current Git status. Compare the entry SHA with live `main`, use the latest verified artifacts, and preserve the 12 original worktrees and all 92 expanded Task 5 paths, modes and hashes.
