# Screenshot review and suggested captions

Reviewed all nine existing Week 7 Chrome captures. Paths below are relative to the repository root. The images are unchanged; the [browser replay](../week-07/reproducibility/browser-replay.txt) and [fixture definitions](../week-07/verify.py) supply the input and result context that is not visible in cropped result views.

## Suggested academic figure sequence

| Figure | Exact path | Suggested caption |
|---|---|---|
| 1 — Website input and output | [`evidence/week-07/website.png`](../week-07/website.png) | Website Check shows the submitted `https://example.com` URL, upstream HTTP 200, HTTPS, measured duration, and warnings for three missing security headers in this run. |
| 2 — Dockerfile result | [`evidence/week-07/dockerfile.png`](../week-07/dockerfile.png) | The standalone Dockerfile workflow reports eight passing static findings for the supplied text fixture, with explanations and suggested actions. It does not execute the Dockerfile. |
| 3 — Project input validation | [`evidence/week-07/upload-validation.png`](../week-07/upload-validation.png) | The Project Analysis form exposes selected files and editable relative paths. A 5,000,001-byte synthetic selection is rejected at the 5,000,000-byte total limit before upload. |
| 4 — Risky output | [`evidence/week-07/project-risky.png`](../week-07/project-risky.png) | Analysis of the accepted 10-file risky fixture reports overall `FAIL`. The result separates module outcomes from incomplete coverage. |
| 5 — Corrected output | [`evidence/week-07/project-corrected.png`](../week-07/project-corrected.png) | Analysis of the accepted 11-file corrected fixture reports overall `WARNING`. Dependency, secret, and health/reliability checks pass while remaining warnings and coverage gaps are visible. |

Figure 3 is a separate rejected-input test. Figures 4 and 5 are the outcomes of successful multipart submissions of different synthetic fixtures. Pair these with the [usage examples](../../README.md#usage-examples) rather than implying the oversized input produced an analysis result.

## Other reviewed captures

| Exact path | Use / suggested caption |
|---|---|
| [`evidence/week-07/project-findings.png`](../week-07/project-findings.png) | Optional detail figure: Compose findings show rule identifiers, relative source paths, explanations, and suggested actions. The visible successful checks are not an overall pass. |
| [`evidence/week-07/nested-inventory.png`](../week-07/nested-inventory.png) | Optional boundary figure: a mobile-width view wraps a very long UTF-8 filename and retains it in the inventory. The `UNSUPPORTED` status shows that path retention is not evidence that the item was analyzed. |
| [`evidence/week-07/reproducibility/project-risky-replay.png`](../week-07/reproducibility/project-risky-replay.png) | Replay evidence: the clean snapshot reproduces the risky fixture's `FAIL` and incomplete coverage. The original is clearer as the main comparison figure. |
| [`evidence/week-07/reproducibility/website-check-replay.png`](../week-07/reproducibility/website-check-replay.png) | Replay evidence: the clean snapshot reproduces upstream HTTP 200 and the selected header warnings. The displayed duration is one observation, not a benchmark. |
