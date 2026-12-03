# Hardening 05 — Health & Reliability verification

Branch: `fix/health-reliability-analysis`. Baseline: `6e7d19d408e990e2dbc26db929d64b7a34ccfc97` (453 tests across 39 suites).

| Rule or area | Correction |
|---|---|
| `HEALTH-001`–`004` production settings | Evaluate `prod` and `production` separately using the shared bounded resolver. Later applicable documents win within a file; profile files take precedence over base files. Same-rank conflicts and potentially applicable unsupported selectors remain unresolved. |
| `HEALTH-001` exposure | Recognize `health` as the endpoint ID, apply exclusions and endpoint-specific controls, and honor the management port and global access cap. |
| `HEALTH-002` probes | Normalize supported scalar and list forms. Warn on empty groups or decisive explicit disablement. |
| `HEALTH-003` disclosure | Include explicit group overrides. An applicable `always` warns regardless of unresolved roles. |
| `HEALTH-004` and `RELIABILITY-001` durations | Use Spring Boot's duration grammar for shutdown and exact explicit-unit durations for container timing, within the seven-day policy. Startup cadence can be faster. Missing or unresolved timing is `NOT_CHECKED`. |
| `DOCKER-008` and `RELIABILITY-001` command form | Empty exec arrays do not establish a test. Detected heredoc bodies are still skipped. |
| `RELIABILITY-002` dependencies | Redact nonliteral targets before formatting identifiers. Distinguish absent, malformed, disabled, missing and usable target checks; recognize literal Compose string commands and escaped dollars. |
| `RELIABILITY-003` resources | Keep exact decimal values, validate positive representable bytes and bounded CPU/PID counts, and compare service/deploy declarations in normalized units. |
| Limits and inventory | File and declaration limits are distinguished. Use per-file outcomes from the same isolated evaluation; skipped and truncated files receive no analyzed credit from this module. |

## Verification

- Identical 58-case checkpoint: [38 expected failures before](before.txt); [58 passed after](after.txt). Assertions were retained.
- Three fresh focused runs ([first](focused-1.txt), [second](focused-2.txt), [third](focused-3.txt)) passed at 280 tests each, including Spring, Compose, Dockerfile and analyzer isolation.
- Java 17.0.12 `mvn -B -ntp clean verify`: [520 passed across 40 suites](clean-verify.txt), no failures, errors, or skips. The [executable JAR](jar-verification.json) contains all changed backend classes.
- [Frontend build](frontend.txt): `npm ci` installed 24 packages and `npm run build` produced the production bundle.
- [Packaged API](api-results.json) and [production browser](browser-results.json): all three fixtures returned HTTP 200. Health results were `WARNING` (risky, 13 findings), `PASS` (corrected, 10), and `NOT_CHECKED` (regression, 10). Regression preserved `PARSE_ERROR` for the malformed Compose input. Standalone `CMD []` warned, blank text returned HTTP 400, and the synthetic dependency fallback was absent from the entire response. The browser showed no page, console, or request errors.
- `git diff --check` passed. [Preservation](preservation.txt): 12 original worktrees unchanged; all 92 pending Task 5 paths, modes and hashes matched their checkpoints.

This evidence is pre-integration. The module only analyzes supplied static configuration. Runtime profile activation, external imports, inherited image healthchecks, merged Compose overrides and platform enforcement are out of scope. NFR-02 and NFR-03 remain **PARTIAL**.
