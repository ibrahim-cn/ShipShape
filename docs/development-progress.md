# ShipShape development checkpoint

- **Current phase:** 8 — ZIP intake verified; publication gate.
- **Active branch / worktree:** `feature/project-source-intake` / `shipshape-intake`.
- **Last verified published main at entry:** `43e023130df11a827ea7efa8694a0eea8518d4c2` (551 tests, 46 suites).
- **Completed:** Phases 1–7 are published; JSON export passed nine frontend tests and browser smoke.
- **Acceptance:** Bounded archive intake, shared admission, unchanged project schema, deterministic rejection and integration tests, and packaged browser check.
- **Evidence:** [Report verification](../evidence/report-export/) and [ZIP verification](../evidence/project-intake/).
- **Limitations:** Static checks do not verify runtime behavior. NFR-02 and NFR-03 are PARTIAL. Live AWS deployment is `BLOCKED_PENDING_APPROVAL`.
- **Unresolved blockers:** None at entry from repository, branch, or preservation checks.
- **Next action:** Publish ZIP intake (562 backend, nine frontend, production browser smoke), then package ShipShape's containers. PDF and remote GitHub intake are deferred.

## Pending phases

9. Containerized deployment.
10. GitHub Actions verification.
11. AWS deployment preparation and approval packet.
12. Final system validation.
13. Documentation and academic portfolio.

Recovery: start from the active worktree and current Git status. Compare the entry SHA with live `main`, use the latest verified artifacts, and preserve the 12 original worktrees and all 92 expanded Task 5 paths, modes and hashes.
