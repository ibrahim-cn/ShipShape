# Week 8 documentation audit

## Organization and consistency

- The portfolio README links to the API, component design, original requirements, verified Week 7 evidence, and Week 8 report material. The detailed [Week 7 README](https://github.com/ibrahim-cn/ShipShape/blob/16a3069a348d74349304d41c0d4f4d36efec8280/README.md) remains available at its published commit.
- The current component design had a stale sentence listing the project upload UI as planned. It now describes the browser integration. The Week 3 Mermaid/PNG remain historical design artifacts. The AWS selection document now records the deployed EC2 Compose architecture rather than the earlier Amplify/Lambda plan; the [diagram guide](architecture-diagram-guide.md) distinguishes the historical diagram from the running system.
- Source requirements are traceable through the tracked [Week 6 report excerpts](../week-06/requirement-excerpts.txt); the original PDFs were not part of this checkout. Historical timing and security evidence are labeled by week. The current code uses Java `HttpClient` and validates selected headers in `WebsiteCheckService`, so the new report does not reuse older component or client descriptions as if they were current.

## Sensitive information review

- A path-pattern review found an absolute user path in the historical `evidence/week-04/backend-tests.txt` log. Its value is omitted here, and the historical log is preserved. Use sanitized Week 7/8 evidence in the portfolio and demonstration.
- Credential-format signatures in the baseline text scan were confined to nine test/fixture files. Those files contain synthetic detection samples and rejection cases. The report uses fixture names and aggregate findings without transcribing credential values. This was a review of tracked text, not a certification of all repository history.
- The nine Week 7 screenshots were reviewed as existing evidence and linked in place. The [original replay](../week-07/reproducibility/browser-replay.txt) records that the synthetic credential and source markers were withheld from API and browser output.

## Verification results

Week 8 documents the published Week 7 baseline and reuses its application verification: 335 backend tests, eight Chrome scenarios, seven multipart boundary checks, and six reproducibility checks. The later restricted AWS deployment is recorded in [AWS deployment and recovery](../../docs/aws-deployment.md); it does not change the Week 8 application results or the NFR-02/NFR-03 verdicts.

| Check | Observed result |
|---|---|
| Repository links | 160 local Markdown link and anchor checks across 38 documents; zero broken links. All five external technology references in the new README returned HTTP 200 after redirects. The cited historical Git objects were present. |
| Documentation and signatures | `git diff --check` and whitespace checks for new Markdown passed. All nine original requirement IDs are present. No personal-path or credential-format signatures were found in the nine Week 8 document changes. |
| Baseline and preservation | HEAD remained at `16a3069`. Exactly two tracked Markdown files changed and seven Week 8 documents were added. Application source, historical evidence (including all nine Week 7 screenshots), and all six prior worktree states were unchanged. |
