# ShipShape frontend redesign — preservation and verification

Baseline: GitHub `main` at `d86ba00ba92f3ef23310d91de6644c23d15b00a4`, [hosted run 48171868952](https://github.com/ibrahim-cn/ShipShape/actions/runs/48171868952). The frontend and backend source trees match the deployed `0a28072ae8d580a98e19da32c52c743051ef9398`. This branch is a pre-deployment candidate.

| Surface | Baseline behavior that must remain | Candidate verification |
|---|---|---|
| `/` and workflow tabs | One SPA. Website, Dockerfile and Project workspaces, keyboard arrows/Home/End, drafts and results retained when switching, edits invalidate stale results. | Browser navigation and retained-form checks; Overview is the new default. |
| Website input | Enter public URL; reject blank locally; submit trimmed text to `POST /api/checks/website`; server validates URLs and redirects. Prevent duplicate requests; announce waiting and report typed errors. | Browser blank, invalid and public inputs; backend URL and timeout suites. |
| Website output | Source URL, reachability, upstream status (distinct from reachability), TLS and both schemes, milliseconds, checked headers and values, finding explanations/actions, missing-data states. | Actual result and sanitized export; result shape tests. |
| Dockerfile input | Paste text; preserve content; character count, blank and 100,000-character validation; `POST /api/checks/dockerfile`; static parsing only. Dockerfiles can also be selected as project files. | Browser paste, boundary, safe and risky checks; Dockerfile suite. |
| Dockerfile output | Overall and finding status, checks counted by status, severity/rule data when supplied, explanations/actions and no-findings state. | Actual API response and JSON export. |
| Project file selection | Native picker supports one or many files, cumulative selection, removable rows, selected count/bytes, and editable relative paths. Drag and drop must enter the same pipeline. | Picker, drop, removal, editing, keyboard, inventory checks. |
| File constraints | 1–200 files, 512,000 bytes per file, 5,000,000 in total; project name optional (120, no control characters); project-relative paths with max lengths, no absolute/dot/duplicate paths, preserve browser and server normalization. | Intake tests, browser validation, existing backend admission tests. |
| ZIP | Choose one archive (1,000,000 compressed bytes), optional project name, `POST /api/projects/analyze/zip`; server keeps archive expansion, count, ratio and path restrictions. | Picker/drop, remove, size/invalid ZIP, response parity. |
| Project file API | `POST /api/projects/analyze/files`: multipart `files` and optional `projectName`; preserve browser boundary, filenames and response schema. Shared one-at-a-time UI submit guard for files and ZIP. | Actual multipart/ZIP, duplicate prevention, typed API tests. |
| Project overview | Project name, aggregate status, explicit incomplete coverage, complete implementation/not-checked lists and per-module counts/status. Unchecked modules do not gain coverage. | Compare equivalent reports; inspect module and coverage UI. |
| Readiness | Same score algorithm, unavailable/provisional/complete distinctions, applicable/covered counts, critical blockers, next actions and calculation explanation. | Existing score tests and actual export comparison. |
| Findings | Total status/severity counts independent of filters; search and status, severity and module filters combine; pages of 30; reset on filter change; details, rule, severity, path/line, service, recommendation, advisory provenance and limitations. | Keyboard disclosure, filter combinations/empty, previous/next, data parity. |
| Inventory and limitations | Display normalized paths, type, size and analysis status; continue to explain limited coverage. | File and archive result inspection. |
| JSON export | Working downloads for all 3 workflows with existing filenames, schema and 4 MiB bound; sanitizes fields, preserves score/coverage, reports export failures. | Browser downloads and existing export tests. |
| Error states | Inline input errors, bounded request loading, structured API errors, network/timeout/saturation/unexpected handling, no proxy HTML or secret output. | Browser invalid/offline scenarios; existing transport and admission tests plus UI message tests. |
| Appearance and navigation | Native controls, keyboard access, visible focus, reduced motion, consistent light/dark surfaces, persistent theme only. | Viewport/theme matrix and actual browser inspection. |

## Analysis capabilities

| Capability | Existing workflow / module | Evidence source |
|---|---|---|
| Website Check | Website API | Public HTTPS and invalid input |
| Dockerfile Analysis | Dockerfile API and `DOCKERFILE` | Standalone text and project fixtures |
| Docker Compose Analysis | `COMPOSE` | Compose configuration |
| Secret Detection | `SECRETS` | Synthetic fixtures; values withheld |
| Environment Analysis | `ENVIRONMENT` | Dotenv and references |
| Ignore File Analysis | `IGNORE` | Git and Docker ignore policies |
| Spring Boot Configuration Analysis | `SPRING_CONFIG` | Production-profile configuration |
| Dependency Manifest Analysis | `DEPENDENCIES` | Manifest and lockfile |
| Health & Reliability Analysis | `HEALTH_RELIABILITY` | Compose/Dockerfile/Spring settings |
| CI/CD Pipeline Analysis | `CI_CD` | Workflow configuration |
| Vulnerability Analysis | `VULNERABILITIES` | Disabled by default; approved public-package opt-in only |

API contracts: [API design](../api/api-design.md). Score semantics: [readiness scoring](readiness-scoring.md). The technical ZIP and AWS execution checkpoint remain the release baseline until a separately approved candidate is released and verified.

## Local candidate evidence — 2026-12-09

- JDK 17 Maven `clean verify`: 585 passing tests across 49 suites; 91.63% line and 77.57% branch coverage. The backend source was unchanged throughout the redesign.
- Frontend: 15 baseline and 20 candidate Node tests. Coverage over TypeScript files exercised by the Node suites: 96.10% lines, 81.25% branches, 80.70% functions. The browser checks cover rendered components separately. TypeScript/Vite passed locally and with Node 24 in the production image build.
- Local ARM64 frontend and backend Docker builds passed. The candidate used the exact deployed backend image. Production Compose health, runtime controls, system smoke tests (including bounded saturation), and retained browser smoke passed.
- `frontend/tests/redesign.py` exercised real HTTP responses from two isolated local Compose stacks. Equivalent static results matched the baseline; external website timings were not compared. Candidate multipart and ZIP produced equivalent findings, coverage, scores, and inventory. Website HTTPS returned HTTP 200 with three header warnings; standalone Dockerfile was `PASS` for safe input and `WARNING` for risky input.
- Browser interactions covered keyboard navigation and file selection, theme persistence, drag/drop and limits, removal and paths, loading, offline and invalid input, ZIP, result navigation, report downloads, dialog focus restoration, and combined filters/pagination. No unexpected browser errors were recorded. The sampled text contrast pairs were at least 6.23:1 in light and 6.83:1 in dark mode.
- Before-and-after evidence and raw acceptance summaries are in the separate UI review evidence folder. Current screenshots cover widths 1440, 1024, 768 and 390 in light and dark themes. The visual/browser findings apply to Chromium, not a full cross-browser or accessibility certification.

| Project module | Risky fixture | Corrected fixture |
|---|---|---|
| Dockerfile | WARNING | WARNING |
| Compose | FAIL | WARNING |
| Secrets | FAIL | NOT_CHECKED |
| Environment | FAIL | WARNING |
| Ignore files | FAIL | NOT_CHECKED |
| Spring Boot configuration | FAIL | NOT_CHECKED |
| Dependencies | FAIL | NOT_CHECKED |
| Health and reliability | WARNING | WARNING |
| CI/CD pipeline | FAIL | WARNING |
| Vulnerabilities (default settings) | NOT_CHECKED | NOT_CHECKED |

The combined risky and corrected fixtures returned provisional **0/100 at 0% coverage (355 findings)** and **45/100 at 10% coverage (316 findings)**, respectively. These scores describe the fixture evidence, not a production assessment. In a separately configured local opt-in instance, OSV returned four advisories for the approved lodash fixture and no matches for the approved express fixture; the latter module still showed incomplete coverage (`NOT_CHECKED`).

## Proposed deployment and rehearsed rollback

1. After explicit approval, integrate the reviewed candidate into `main`, wait for the hosted `Verify ShipShape` run for that exact main SHA, and build the proposed ARM64 frontend using the pinned production Dockerfile. Record the source SHA, image IDs and archive checksum. Retain the exact verified backend image for this frontend-only release.
2. Follow the [existing deployment and recovery runbook](deployment-runbook.md). Verify the host identity and startup gates, and retain the prior release environment, checkout, and both image tags before loading anything. The Compose override uses one revision tag for both services, so tag the verified backend image with the candidate revision without changing its image ID. Keep the approved ingress, Caddy/DNS/TLS, and egress configuration in place.
3. In the approved release window, switch the release environment to the verified SHA and recreate only `frontend` using the existing Compose project with `--no-deps --no-build --pull never`. Confirm container health, HTTPS frontend and API health, and representative real website, Dockerfile, multipart/ZIP, and export workflows before updating the final technical package.
4. If a critical check fails, restore the prior release environment and recreate only `frontend` with the prior image. Confirm the prior UI, exact container image, and API `UP` before ending rollback. The local Compose rehearsal verified the previous frontend image `sha256:a62f9f41dea232c62644de00bb352600186b14638bccd664a895426a833c7509`, the prior UI, and HTTP 200 / `UP`, then restored the candidate without replacing the backend container. The original ARM64 rollback archive still matches SHA-256 `f68b0e3f751c623f086e8a9a737868afc64d41ed0ac8471d2fb7fee317837771`.
