# ShipShape development checkpoint

- **Current phase:** 13 — final portfolio and documentation verified locally; publication gate.
- **Active branch / worktree:** `docs/final-portfolio` / `shipshape-portfolio`.
- **Latest verified executable baseline on published main:** `3d6a9292797b4f4dec1f03d2ab4656064fc2b9c5` (563 backend tests, 48 suites; nine frontend tests). The portfolio commit updates documentation only.
- **Completed:** Phases 1–12 published. Packaged Compose/API/browser and hosted final-system verification passed. The AWS packet was linted offline. Portfolio links and both demonstration ZIPs were verified.
- **Acceptance:** Match current functionality, preserve original requirement IDs and historical submissions, provide executable demo fixtures and verify publication.
- **Evidence:** [System validation](../evidence/final-system/), [hosted verification](../evidence/github-actions/), [traceability](../evidence/week-08/requirements-traceability.md) and [demo](portfolio-demo.md).
- **Limitations:** Static checks do not verify runtime behavior. NFR-02 and NFR-03 are PARTIAL. Live AWS deployment is `BLOCKED_PENDING_APPROVAL`.
- **Unresolved blockers:** AWS live deployment requires approval. The first main CI failure remains documented; the subsequent main run passed.
- **Next action:** After the final documentation is published, obtain explicit approval for the AWS region, resources, budget, IPv4 reviewer CIDR, DNS and release. Follow the [deployment runbook](aws-deployment.md) only after approval.

## Pending phases

Live AWS deployment remains `BLOCKED_PENDING_APPROVAL`. PDF export and remote GitHub intake are deferred. Re-check `git ls-remote origin refs/heads/main` for the exact release-documentation SHA.

Recovery: start from the active worktree and current Git status. Compare the entry SHA with live `main`, use the latest verified artifacts, and preserve the 12 original worktrees and all 92 expanded Task 5 paths, modes and hashes.
