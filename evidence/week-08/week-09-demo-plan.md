# Week 9 demonstration plan

## Preparation

- Start from the [published Week 7 baseline](https://github.com/ibrahim-cn/ShipShape/commit/16a3069a348d74349304d41c0d4f4d36efec8280) or a documentation-only checkout of the same application. Follow the [README startup steps](../../README.md#run-locally). Confirm `http://localhost:8080/api/health` returns `UP` and the UI opens on port 5173.
- Prepare the [risky and corrected synthetic folders](../../backend/src/test/resources/health-reliability/) and the [standalone Dockerfile text](../../README.md#usage-examples). Keep the [screenshots](screenshots.md), [verification record](../week-07/reproducibility.txt), and final student-drawn architecture diagram ready.

## Suggested seven-minute sequence

| Time | Show | Expected observation |
|---|---|---|
| 0:00–1:00 | Problem, objectives, and final architecture diagram. | Explain the three UI paths, local API, outbound website boundary, and request-scoped static analyzer pipeline. |
| 1:00–2:15 | Enter `https://example.com` in **Website Check**. | Read upstream HTTP status, final scheme, elapsed time, header findings, and an example recommendation. The recorded run reached HTTP 200; timing and headers can vary. |
| 2:15–3:15 | Paste the README sample in **Dockerfile Analysis**. | Show the eight core findings and explain why static rule success does not show that a container runs. |
| 3:15–5:30 | In **Project Analysis**, select `Dockerfile`, `compose.yml`, and the production configuration from the risky folder. Set the Spring file's relative path to `src/main/resources/application-prod.yml`, analyze, and repeat with the corrected folder and `src/main/resources/application-prod.properties`. | Show the inventory retaining the path, then compare `HEALTH_RELIABILITY` (`WARNING` → `PASS`). Read a recommendation and point out incomplete coverage. These three-file samples are distinct from the 10-/11-file mixed fixtures in the Week 7 replay. |
| 5:30–6:30 | Show the Week 7 verification and the original requirement statuses. | Report 335 tests, eight browser scenarios, seven multipart boundaries, and six reproducibility checks; explain why the live DNS/connection and timeout requirements are still partial. |
| 6:30–7:00 | Conclude and shut down. | Restate the scope: local integration and static findings. `CI_CD` and `VULNERABILITIES` remain `NOT_CHECKED`. Stop both server terminals with `Ctrl+C`. |

If external connectivity or the local demo is unavailable, show the relevant [recorded Week 7 captures](screenshots.md) and [replay log](../week-07/reproducibility/browser-replay.txt), identified as prior evidence. Use the mixed-fixture replay to illustrate all eight analyzer modules rather than implying the three-file sample fully verifies them.
