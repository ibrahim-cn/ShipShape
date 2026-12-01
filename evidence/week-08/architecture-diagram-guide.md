# Architecture diagram guide — Week 3 to Week 7

Draw the running local system with the Week 3 design as the historical comparison. Sources: the [original Week 3 diagram](https://github.com/ibrahim-cn/ShipShape/blob/7b87e324a7af57788ba30163d38d10553d848140/architecture/shipshape-architecture.mmd), [component design](https://github.com/ibrahim-cn/ShipShape/blob/c6dd2475ba70c1c6658eb784bd102b8465461d9d/architecture/component-design.md), [planned API](https://github.com/ibrahim-cn/ShipShape/blob/a00f8f722350290b45fc488a4967b082934d1804/api/api-design.md), and [AWS selection](../../architecture/aws-service-selection.md). The [Week 7 component design](../../architecture/component-design.md) and [API contract](../../api/api-design.md) describe the integrated system.

## What changed

| Week 3 design | Week 7 implementation to draw |
|---|---|
| React/TypeScript frontend submits a URL or uploads a Dockerfile to the Java/Spring REST backend. | Three React tabs: Website Check, standalone Dockerfile text, and Project Analysis with a multi-file picker and editable relative paths. Vite forwards `/api` from `localhost:5173` to Spring Boot/Tomcat on `localhost:8080`. |
| `POST /api/v1/website-checks` and multipart `POST /api/v1/dockerfile-analysis`. | `POST /api/checks/website` and `POST /api/checks/dockerfile` use JSON. `POST /api/projects/analyze/files` uses multipart upload. Add `GET /api/health` for startup verification. |
| URL validator, readiness checker, and HTTP target; connection-stage protection was planned. | `UrlValidator` and DNS checks precede outbound requests; `WebsiteCheckService` manages redirects and checks every destination. Annotate the gap: the connection is not pinned to the validated IP. |
| One Dockerfile rule analyzer and a conceptual Result Formatter with Pass/Warning/Fail. | Both Dockerfile workflows share `DockerfileAnalysisService`. Project upload adds `ProjectInputService`, `ProjectContext`, and the `ProjectAnalyzer` pipeline. The formatter responsibilities are in the response DTOs and services; there is no standalone formatter process. Add findings, inventory, and coverage with explicit untested states. |
| Planned hosting: Amplify → API Gateway HTTP API → Lambda, with CloudWatch and AWS Budgets. | Locally running Vite and Spring Boot only. Put AWS in a separate dashed **planned** note if the comparison needs it. There is no verified cloud deployment, database, or persistent analysis store. |

## Boxes and interface labels

| Diagram box | Exact implementation / interface |
|---|---|
| Browser UI | `App.tsx` routes the three modes. `UrlCheckForm` → `CheckResult`; `DockerfileCheckForm` → `DockerfileResult`; `ProjectUploadForm` → `ProjectAnalysisResult`. [Frontend source](../../frontend/src/). |
| Local development proxy | [`vite.config.ts`](../../frontend/vite.config.ts): `localhost:5173`, relative `/api` requests forwarded to `http://localhost:8080`. Keep it inside the local setup, not an AWS box. |
| REST boundary | [`controller/`](../../backend/src/main/java/com/shipshape/backend/controller/): `WebsiteCheckController` (`POST /api/checks/website`, `{"url":"…"}`); `DockerfileAnalysisController` (`POST /api/checks/dockerfile`, `{"content":"…"}`); `ProjectAnalysisController` (`POST /api/projects/analyze/files`, repeated multipart `files` parts plus optional `projectName`); `HealthController` (`GET /api/health` → JSON `UP`). |
| Website network path | `UrlValidator`, `WebsiteCheckService.DnsResolver`, `WebsiteCheckService`, Java `HttpClient`, and the external public site. The service performs HTTP(S) GETs, discards response bodies, and evaluates status, duration, final scheme, and three selected headers. |
| File input boundary | `ProjectInputService` validates and normalizes paths, rejects unsafe or duplicate paths, bounds file count and byte sizes, and classifies content into `ProjectContext` / `ProjectFile`. Multipart filenames carry relative paths. Unsupported input is reflected in the inventory. |
| Shared static pipeline | `ProjectAnalysisService` injects the [`ProjectAnalyzer`](../../backend/src/main/java/com/shipshape/backend/service/ProjectAnalyzer.java) implementations, calls `module()` and `analyze(ProjectContext)`, and merges `analyzedFiles(...)` output with the findings. Draw one grouped module box (listed below). |
| Results and errors | `WebsiteCheckResponse`, `DockerfileAnalysisResponse`, and `ProjectAnalysisResponse` return JSON. `GlobalExceptionHandler` returns a structured HTTP 400 for rejected inputs; an accepted project may instead return HTTP 200 with `FAIL` findings. `Finding` carries status, explanation, and suggested action; project results add provenance and coverage. |

Inside the grouped analyzer box, list the eight implementations:

| Module | Implementing class |
|---|---|
| `DOCKERFILE` | `DockerfileProjectAnalyzer` (uses `DockerfileAnalysisService`) |
| `COMPOSE` | `ComposeProjectAnalyzer` |
| `SECRETS` | `SecretProjectAnalyzer` |
| `ENVIRONMENT` | `EnvironmentProjectAnalyzer` |
| `IGNORE` | `IgnoreProjectAnalyzer` |
| `SPRING_CONFIG` | `SpringConfigProjectAnalyzer` |
| `DEPENDENCIES` | `DependencyProjectAnalyzer` |
| `HEALTH_RELIABILITY` | `HealthReliabilityProjectAnalyzer` |

`CI_CD` and `VULNERABILITIES` are unimplemented coverage entries (`NOT_CHECKED`), not analyzer boxes.

## Arrows and security boundaries

1. **Website:** user enters URL → browser sends JSON via Vite → controller → website service → URL/DNS validation → outbound HTTP(S) GET → upstream status/headers → website response JSON → browser. Draw the redirect loop back through validation before the next GET. Return submitted/final scheme, measured time, status, headers, and findings to the result view.
2. **Standalone Dockerfile:** pasted text → browser JSON → controller → `DockerfileAnalysisService` → static findings → browser. Link the project Dockerfile analyzer to the same service. There is no Docker build or container execution arrow.
3. **Project files:** selected text files and relative paths → browser-generated `FormData` boundary → Vite → Tomcat multipart parser → project input service → request-scoped project context → eight analyzers → aggregation → project response JSON → browser. Label the response with overall status, `coverageComplete`, implemented/incomplete/not-checked modules, file inventory, findings, and limitations. The project UI preserves `PASS`, `WARNING`, `FAIL`, `NOT_CHECKED`, `NOT_APPLICABLE`, and `ERROR`.
4. **Health and errors:** health route returns API availability; it does not measure uploaded services. A rejected input returns a JSON error to the browser instead of an analysis result.

Place a boundary at the API for untrusted uploads and one before outbound website access. Label the project limit as 200 files, 512,000 bytes/file, 5,000,000 bytes total, and relative paths up to 500 characters. Tomcat accepts up to 201 multipart parts, including the optional name, with a 2 KB part header limit; `file-size-threshold=0B` permits servlet temporary disk spooling. The application does not persist, execute, or forward uploaded content. Draw no network arrows out of the static pipeline. Place aggregate findings and coverage side by side so the diagram does not imply that a static result proves production readiness.
