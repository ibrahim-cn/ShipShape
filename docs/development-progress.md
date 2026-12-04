# ShipShape development checkpoint

- **Current phase:** 6 — deterministic project readiness scoring.
- **Active branch / worktree:** `feature/readiness-score` / `shipshape-score`.
- **Last verified published main at entry:** `3500d62a2a4895118e75da114ffccc97b283e4b6` (551 tests, 46 suites).
- **Completed:** Phases 1–5 are published; the dashboard passed packaged browser checks.
- **Acceptance:** Explainable penalties, duplicate resistance, critical cap, truthful provisional states and independent coverage; unit and production browser checks.
- **Evidence:** [Dashboard](../evidence/readiness-dashboard/) and [score model](readiness-scoring.md).
- **Limitations:** Static checks do not verify runtime behavior. NFR-02 and NFR-03 are PARTIAL. Live AWS deployment is `BLOCKED_PENDING_APPROVAL`.
- **Unresolved blockers:** None at entry from repository, branch, or preservation checks.
- **Next action:** Publish the verified score (six scoring cases, packaged browser smoke, 551 backend tests), then start JSON report export.

## Pending phases

7. JSON report export; PDF optional.
8. Secure ZIP intake; public GitHub intake optional.
9. Containerized deployment.
10. GitHub Actions verification.
11. AWS deployment preparation and approval packet.
12. Final system validation.
13. Documentation and academic portfolio.

Recovery: start from the active worktree and current Git status. Compare the entry SHA with live `main`, use the latest verified artifacts, and preserve the 12 original worktrees and all 92 expanded Task 5 paths, modes and hashes.
