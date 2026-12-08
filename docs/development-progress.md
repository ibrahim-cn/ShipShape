# ShipShape development checkpoint

- **Current phase:** 12 — restricted AWS demonstration accepted; final package and hosted CI verification.
- **Active branch / worktree:** `feature/aws-deployment-recovery` / `shipshape-aws-recovery`.
- **Last verified published main at entry:** `5af5d48f7c5bc852f0e87c57b1ddd665cbb68a4f` (563 tests, 48 suites).
- **Completed:** Phases 1–10 published; hosted branch verification passed Maven, frontend, containers, browser and artifact upload. The reviewed AWS stack was deployed; direct HTTPS, browser acceptance, security boundaries, and a second controlled reboot passed.
- **Acceptance:** `LIVE_ACCEPTANCE_PASS_WITH_LIMITATIONS`: valid direct TLS, API `UP`, 94/100 provisional browser score, 20% coverage, 64 findings, zero console errors, IMDS denied, egress probes denied, and host-key persistence across reboot.
- **Evidence:** [Containerization](../evidence/containerization/), [CI](../evidence/github-actions/), [AWS deployment and recovery](aws-deployment.md), and [deployment runbook](deployment-runbook.md).
- **Limitations:** Static checks do not verify runtime behavior. NFR-02 and NFR-03 remain PARTIAL. The Website positive target is `example.com` because no owned HTTPS target was supplied. Reviewer-side HTTPS was not tested. The operator `/32` rule is dynamic. The single host has no availability SLA.
- **Unresolved blockers:** Teardown requires owner authorization. Hosted CI must be rechecked for the documentation commit. CloudFormation drift detection cannot resolve `Host` because the execution role lacks `ssm:ListAssociations`; do not change IAM without approval.
- **Next action:** Commit and push the deployment/recovery documentation, verify hosted CI, then build the final technical package with checksums and the completion matrix.

## Pending phases

13. Final technical package and completion matrix.

Recovery: start from the active worktree and current Git status. Compare the entry SHA with live `main`, use the latest verified artifacts, and preserve the existing worktrees and all 92 expanded Task 5 paths, modes and hashes.
