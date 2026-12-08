# ShipShape — Pre-Deployment Readiness Checker

ShipShape is a web application that checks public website responses and analyzes selected project files before deployment. It reports findings with explanations, suggested actions, and explicit coverage gaps. The [published Week 7 baseline](https://github.com/ibrahim-cn/ShipShape/commit/16a3069a348d74349304d41c0d4f4d36efec8280) is the verified application described here. A restricted AWS demonstration is deployed; see [AWS deployment and recovery](docs/aws-deployment.md).

[Quick start](#run-locally) · [Usage examples](#usage-examples) · [Architecture](#architecture) · [AWS deployment](docs/aws-deployment.md) · [Verification and report](evidence/week-08/README.md)

## Problem and objectives

Basic deployment checks are easy to overlook when website behavior, container definitions, and application settings are reviewed separately. ShipShape brings those checks into one browser workflow. Its objectives are to show what an actual HTTP response reveals, catch supported configuration issues without executing project files, and make it clear which checks still need manual or runtime verification.

## Main features

| Workflow | What it checks |
|---|---|
| **Website Check** | Reachability, upstream HTTP status, elapsed time across redirects, final HTTPS use, and basic checks for HSTS, Content Security Policy, and X-Content-Type-Options. |
| **Dockerfile Analysis** | Paste text to evaluate eight core rules, including the base image tag, final-stage user, startup command, and Health Check. Bounded parsing handles variable references, heredocs, COPY/ADD operand forms, continuations, and broad permission patterns; unsupported or skipped syntax is reported explicitly. |
| **Project Analysis** | Select files and edit their project-relative paths. Static modules include Dockerfile, Compose, secrets, environment, ignores, Spring Boot, dependencies, health/reliability, and CI/CD pipelines. Optional OSV advisory queries cover explicitly approved public packages. |

Project results show the overall status, per-module summaries, file inventory, findings, recommendations, and limitations. `NOT_CHECKED`, `NOT_APPLICABLE`, and `ERROR` are distinct from `PASS`, `WARNING`, and `FAIL`. A passing static finding does not establish runtime health or production readiness.

Use the project finding search and filters to narrow by status, severity or module. Expand a finding for its context and suggested action. Result counts and incomplete module indicators describe the entire analysis, even while findings are filtered.

Download a versioned JSON report from any completed analysis. The browser exports the displayed result without re-running the check, with a 4 MiB limit. Project reports include the [readiness score and coverage](docs/readiness-scoring.md); website exports omit URLs and header values. File paths and sanitized recommendations are included, so review a report before sharing it. PDF export is deferred.

## Architecture

The React client sends relative `/api` requests to the Vite development proxy on port 5173. The proxy forwards them to Spring Boot with embedded Tomcat on port 8080. The website service validates destinations before outbound requests and revalidates redirects. The project endpoint validates uploads, builds a request-scoped context, and runs the shared static analyzers. Responses return to the browser as JSON.

| Interface | Input |
|---|---|
| `GET /api/health` | API availability check. |
| `POST /api/checks/website` | JSON with `url`. |
| `POST /api/checks/dockerfile` | JSON with Dockerfile `content`. |
| `POST /api/projects/analyze/files` | Browser-generated `multipart/form-data` with repeated `files` parts and optional `projectName`. |
| `POST /api/projects/analyze/zip` | One `archive` ZIP part and optional `projectName`; same project response. |

See the [API contract](api/api-design.md), [component design](architecture/component-design.md), and [diagram guide: Week 3 to Week 7](evidence/week-08/architecture-diagram-guide.md).

## Technology stack

| Layer | Stack |
|---|---|
| Frontend | React 19, TypeScript 5.9, Vite 8, npm with a committed lockfile |
| Backend | Java 17, Spring Boot 4.1.2, Spring MVC/Tomcat, Maven |
| Verification | JUnit/Spring test suite, Playwright with Chrome for the recorded browser checks |

## Run locally

### Prerequisites

- JDK 17 (`JAVA_HOME` set to that JDK) and Maven 3.9+.
- Node.js 20.19 or later on the 20.x line, or 22.12 or later, with npm.
- A browser, `curl` for the health check, free ports **8080** and **5173**, and writable temporary storage. The first build needs Maven and npm registry access or populated caches. Live Website Check needs network access to the submitted public site.

### Start the application

Run each block from the repository root in a separate terminal:

```sh
cd backend
mvn spring-boot:run
```

```sh
cd frontend
npm ci
npm run dev
```

Open [http://localhost:5173](http://localhost:5173). In another terminal, verify that the API responds with `status: UP`:

```sh
curl -fsS http://localhost:8080/api/health
```

### Configuration and shutdown

The default proxy is in [`frontend/vite.config.ts`](frontend/vite.config.ts). If you change the backend port, update the proxy target. Upload settings are in [`application.properties`](backend/src/main/resources/application.properties): the browser and API enforce **200 files**, **512,000 bytes per file**, and **5,000,000 bytes total**. The servlet accepts 201 parts, including the optional project name, and can spool nonempty parts to temporary disk storage immediately at `file-size-threshold=0B`. The application does not persist uploads. Press `Ctrl+C` in both server terminals when finished.

### Run with Docker Compose

From this trusted repository, run `docker compose up --build --wait`, then open [http://127.0.0.1:4173](http://127.0.0.1:4173). The frontend proxies `/api` to the backend on the Compose network; the backend has no host port. The local frontend bind is loopback-only. Set `SHIPSHAPE_PORT` to override the frontend port. Shut down this stack with `docker compose down`.

Both containers run without root, capabilities, or writable root filesystems. Temporary files are bounded in tmpfs. Image stages pin base-image digests and install only ShipShape's own pinned build dependencies. The AWS demo uses Caddy for HTTPS and a host nftables policy for egress; production use would still require separate capacity, availability, and monitoring decisions.

The [AWS deployment and recovery record](docs/aws-deployment.md) documents the deployed restricted EC2 host, direct HTTPS verification, reboot recovery, rollback, drift, costs, and teardown. Access remains restricted to approved `/32` sources.

Each website check has one **10-second** deadline through the final response headers, including DNS and redirects. The checker keeps GET semantics and closes the connection without draining the body. `shipshape.limits.website-concurrency` defaults to **4** active checks and `shipshape.limits.multipart-concurrency` to **2** active uploads, with independent admission and JSON HTTP `503` on saturation. These are conservative starting points for a low-resource deployment: they bound concurrent DNS/socket work and limit simultaneous temporary files and CPU-heavy project analyses. Tune them against the instance's CPU, memory and temporary storage.

Project Analysis defaults to **4 analyzer workers and a queue of 4** (`shipshape.limits.analyzer-concurrency`), **2,000 ms per module** (`shipshape.limits.analyzer-timeout-ms`, including queue time), and **10,000 ms for analysis after reading the input** (`shipshape.limits.project-analysis-timeout-ms`). A failed module yields a sanitized `ERROR`; a timed-out, cancelled, or unavailable module is `NOT_CHECKED`. Completed findings remain visible. An upload slot stays held through servlet cleanup and until any of its still-running workers exit.

## Usage examples

### Website Check

Submit `https://example.com`. The recorded run returned upstream HTTP 200 and showed the final HTTPS scheme along with warnings about missing headers. Actual timing and headers depend on the target response.

### Dockerfile Analysis

Paste this synthetic example and select **Analyze Dockerfile**:

```dockerfile
FROM node:20-alpine
WORKDIR /app
COPY package.json .
USER node
HEALTHCHECK CMD true
CMD ["node", "server.js"]
```

This is text for the analyzer, not a build recipe for ShipShape. The recorded standalone result had eight passing core findings.

The analyzer recognizes `$VAR` and `${VAR}` references, zero-padded numeric root users, and broad sources in flagged or JSON `COPY` forms. It skips detected heredocs and reports `DOCKER.SYNTAX` as `NOT_CHECKED`. It does not execute the file or interpret arbitrary shell scripts.

### Project Analysis

Select `Dockerfile`, `compose.yml`, and `application-prod.properties` from the [corrected fixture](backend/src/test/resources/health-reliability/corrected/). Set the properties file's relative path to `src/main/resources/application-prod.properties`, then select **Analyze Project**. The recorded run retained the path in the inventory and returned `HEALTH_RELIABILITY=PASS` with incomplete overall coverage.

Health and reliability checks evaluate supplied production-profile candidates independently and report unresolved timing, dependency, and resource settings as `NOT_CHECKED`. The [Hardening 05 evidence](evidence/hardening-05/) records the fixture and browser results.

Blank or oversized Dockerfiles are reported as `DOCKERFILE.EMPTY` or `DOCKERFILE.LIMIT` and marked `PARSE_ERROR` in the inventory. The standalone Dockerfile endpoint keeps its HTTP 400 validation for those inputs.

## Screenshots

![Website Check result showing the submitted URL, HTTP 200, HTTPS, and header warnings](evidence/week-07/website.png)

*Website Check: one recorded response from `example.com`.*

![Corrected project result showing overall WARNING and separate module coverage](evidence/week-07/project-corrected.png)

*Project Analysis: the corrected mixed fixture still has warnings and incomplete coverage.*

[Project input validation](evidence/week-07/upload-validation.png) · [Risky fixture result](evidence/week-07/project-risky.png) · [Dockerfile result](evidence/week-07/dockerfile.png) · [Figure captions](evidence/week-08/screenshots.md)

## Testing

From the repository root:

```sh
(cd backend && mvn clean verify)
(cd frontend && npm ci && npm run build)
```

The [verified Week 7 record](evidence/week-07/reproducibility.txt) contains **335 passing backend tests**, **8 passing Chrome scenarios**, **7 passing multipart boundary checks**, and **6 passing reproducibility checks**. The clean source snapshot used empty dependency caches on an existing macOS host. The [browser harness](evidence/week-07/verify.py) documents the fixtures and assertions; replay it in a separate copy to preserve the checked-in captures. See the [requirement traceability matrix](evidence/week-08/requirements-traceability.md) for the original acceptance criteria and gaps.

## Repository structure

| Path | Contents |
|---|---|
| [`frontend/`](frontend/) | React interface, API clients, and dev-server proxy. |
| [`backend/`](backend/) | Spring Boot API, analyzers, tests, and synthetic fixtures. |
| [`api/`](api/) · [`architecture/`](architecture/) | Current API and component design, the deployed AWS architecture, and the historical Week 3 diagram. |
| [`docs/`](docs/) | AWS deployment and recovery record, deployment runbook, and project progress notes. |
| [`evidence/week-07/`](evidence/week-07/) | Baseline builds, browser replay, and original screenshots. |
| [`evidence/week-08/`](evidence/week-08/) | Report material, traceability, diagram guide, screenshot captions, and Week 9 demo plan. |

## Known limitations

- Static analysis does not build images or execute uploaded files, health commands, or deployments. Dependency checks use supported manifests and lockfiles; opt-in [OSV lookups](api/api-design.md#dependency-advisory-lookup-vulnerabilities) evaluate approved direct declarations separately.
- Website checks validate every DNS answer and use a direct connection pinned to one approved IP per hop, with the original hostname preserved for HTTPS verification and SNI. Native DNS and analyzers that ignore interruption can retain their bounded slots after the caller returns. The restricted AWS demo verifies egress enforcement and direct HTTPS; production load and availability remain unverified.
- Workflow analysis does not fetch actions or includes, run jobs, or verify hosted approvals. ZIP intake reads bounded entries in memory and uses the same analyzer pipeline. Remote repository intake is deferred. AWS deployment is a single-host, reviewer-restricted demonstration, not a production service.

## Future improvements

Verify connection-stage protection and timeout handling under controlled conditions, measure performance under representative load, and extend static coverage where useful. The restricted AWS demonstration is documented in the [deployment and recovery record](docs/aws-deployment.md); evaluate production availability, observability, capacity, and costs separately before claiming production readiness. See the [implementation results](evidence/week-08/implementation-results.md) and [demonstration plan](evidence/week-08/week-09-demo-plan.md).

## Author and references

Student project by [İbrahim Can (@ibrahim-cn)](https://github.com/ibrahim-cn).

- [Original requirement excerpts](evidence/week-06/requirement-excerpts.txt)
- [Published Week 7 README and detailed rule examples](https://github.com/ibrahim-cn/ShipShape/blob/16a3069a348d74349304d41c0d4f4d36efec8280/README.md)
- [Spring Boot reference](https://docs.spring.io/spring-boot/reference/) · [Vite guide](https://vite.dev/guide/) · [React documentation](https://react.dev/)
- [Docker build best practices](https://docs.docker.com/build/building/best-practices/) · [OWASP Secure Headers Project](https://owasp.org/projects/secure-headers-project)
