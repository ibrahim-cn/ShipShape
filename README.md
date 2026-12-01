# ShipShape: Pre-Deployment Readiness Checker

## Project Description

Preparing a web application for deployment involves several checks, such as verifying website accessibility, HTTPS usage, security headers, and Docker configuration. Developers may overlook some of these issues before publishing their applications. ShipShape aims to make these basic checks easier to perform in one place.

## Objective

The objective of ShipShape is to develop a web-based tool that helps developers identify potential issues before deploying their applications. The system will check a given website URL and analyze Docker configuration files, presenting the results with explanations and possible solutions.

## Target Users

- Software engineering students
- Individual developers
- Small development teams

## Current Status

**Local prototype with website readiness, Dockerfile and Compose analysis, and static secret, environment, ignore-file, Spring Boot configuration, dependency manifest, and health/reliability analysis**

ShipShape has a local React and TypeScript frontend connected to a Java 17 and Spring Boot backend. The frontend provides three checks:

- **Website Check:** submit a public URL, then review reachability, HTTP status, response time, HTTPS usage, security headers, the overall readiness status, and individual findings.
- **Dockerfile Analysis:** paste Dockerfile content, then review rule-based findings for base images, final-stage users, working directories, startup commands, file-transfer instructions, dangerous permissions, health checks, and unsupported syntax.

- **Project Analysis:** select multiple project files, edit their paths relative to the project root, and review overall status, module coverage, file inventory, findings, recommendations, and limitations. The shared pipeline runs Dockerfile, Compose, secret, environment, ignore-file, Spring Boot configuration, dependency manifest, and health/reliability analyzers.

The Dockerfile endpoint is `POST /api/checks/dockerfile`. Dockerfile content is analyzed as text and is never executed. Website checks continue to use `POST /api/checks/website`. The multipart project endpoint is `POST /api/projects/analyze/files`.

The shared project pipeline reports `PASS`, `WARNING`, `FAIL`, `NOT_CHECKED`, `NOT_APPLICABLE`, and `ERROR`, with rule-specific severities and explicit coverage fields. It separates `implementedModules`, `incompleteModules`, and `notCheckedModules`; an overall `PASS` cannot hide incomplete coverage, and a missing Dockerfile or Compose file is reported as `NOT_CHECKED` rather than treated as a pass.

Project findings describe static checks on the submitted files. A passing result does not establish runtime health or production readiness.

Verification for the current implementation recorded:

- The backend test suite completed with **335 passing tests** (0 failures, 0 errors, 0 skipped) under Java 17: 312 baseline tests and 23 health/reliability cases, including 11 duration regressions.
- The Task 4.1 focused secret-correction regression suite completed with **23 passing tests**.
- The frontend production build completed successfully with `npm run build`.
- The [Week 7 reproducibility evidence](evidence/week-07/README.md#clean-snapshot-reproducibility) records the clean build, browser replay, and shutdown checks.

The application currently runs locally only. It has not been deployed publicly.

## Technologies

### Implemented

- **Frontend:** React 19, TypeScript, and Vite 8
- **Backend:** Java 17 and Spring Boot 4.1.2
- **Build tools:** Maven for the backend and npm/Vite for the frontend
- **Version control:** Git and GitHub

### Planned

- **Deployment:** AWS. The application has not been deployed to AWS yet.

## Architecture and API Design

The project design documents are available in the repository:

- [Component design](architecture/component-design.md)
- [Architecture diagram (Mermaid)](architecture/shipshape-architecture.mmd)
- [Architecture diagram (PNG)](architecture/shipshape-architecture.png)
- [API design](api/api-design.md)
- [AWS service selection](architecture/aws-service-selection.md)

The implemented endpoints are `GET /api/health`, `POST /api/checks/website`, `POST /api/checks/dockerfile`, and `POST /api/projects/analyze/files`, as documented in [api-design.md](api/api-design.md).

## Project Structure

```text
ShipShape/
├── backend/        Java 17 + Spring Boot REST API
├── frontend/       React + TypeScript + Vite application
├── api/            API design documentation
├── architecture/   Architecture and AWS service selection documents
└── report/         Weekly academic reports
```

## Implemented Functionality

### FR-01: Website URL Submission, Reachability, and Readiness

- `frontend/src/components/UrlCheckForm.tsx` provides the URL input and submit action.
- `frontend/src/App.tsx` manages the selected check, loading, error, and result state.
- `frontend/src/api/websiteCheck.ts` sends the request to `POST /api/checks/website`.
- `frontend/src/components/CheckResult.tsx` displays the submitted URL, reachability, HTTP status, response time, HTTPS usage, security headers, overall status, and findings.
- `backend/src/main/java/com/shipshape/backend/controller/WebsiteCheckController.java` exposes the endpoint.
- `backend/src/main/java/com/shipshape/backend/service/WebsiteCheckService.java` performs the HTTP request and determines reachability, status, and readiness findings.
- `backend/src/main/java/com/shipshape/backend/util/UrlValidator.java` validates the submitted URL before any request is made.

### Dockerfile Static Analysis

- `frontend/src/components/DockerfileCheckForm.tsx` provides the Dockerfile textarea and analyze action.
- `frontend/src/components/DockerfileResult.tsx` displays the overall status and individual findings.
- `frontend/src/api/dockerfileAnalysis.ts` sends the request to `POST /api/checks/dockerfile`.
- `backend/src/main/java/com/shipshape/backend/controller/DockerfileAnalysisController.java` exposes the endpoint.
- `backend/src/main/java/com/shipshape/backend/service/DockerfileAnalysisService.java` parses the Dockerfile as text and applies the rules.

The analyzer checks:

1. `DOCKER-001`: a readable `FROM` instruction is present. Multi-stage builds are supported through final-stage aliases.
2. `DOCKER-002`: explicit `:latest` and missing tags are warnings; variable references are `NOT_CHECKED`; digest, explicit version, `scratch`, and stage-alias references pass with limitations.
3. `DOCKER-003`: `USER root` or `USER 0` in the final-stage chain is a warning; a literal non-root user passes; missing or variable users are `NOT_CHECKED`.
4. `DOCKER-004`: an explicit `WORKDIR` in the final-stage chain passes; a missing working directory is a warning.
5. `DOCKER-005`: an explicit `CMD` or `ENTRYPOINT` in the final-stage chain passes; a missing explicit startup command is a warning.
6. `DOCKER-006`: remote `ADD`, broad `COPY` without a supplied ignore policy, and archive `ADD` produce warnings; plain `COPY` passes. Its policy check detects a nonblank adjacent `.dockerignore` or a Dockerfile-specific policy. Use `IGNORE` for rule evaluation against a resolved build context.
7. `DOCKER-007`: explicit broad permission patterns such as `chmod 777` or `COPY --chmod=0777` produce warnings.
8. `DOCKER.SYNTAX`: unsupported instruction keywords are reported as `NOT_CHECKED` instead of being silently treated as valid.

Comments, blank lines, leading whitespace, case-insensitive instruction names, CRLF line endings, and backslash line continuations are handled. Evidence contains only `KEYWORD [line N]`; instruction arguments and secrets are never returned. The maximum accepted content length is 100,000 characters.

### Docker Compose Static Analysis

Compose analysis is implemented in the shared multipart project pipeline. It accepts `compose.yaml`, `compose.yml`, `docker-compose.yaml`, and `docker-compose.yml`, then parses each Compose file as data with a restricted SnakeYAML parser. No Compose command, container runtime, shell command, network lookup, or host file resolution is performed. Findings are per service where applicable and include a sanitized `serviceIdentifier` field.

The ten required production-readiness checks are:

1. `COMPOSE-001`: Compose structure validation with a non-empty, string-keyed `services` mapping.
2. `COMPOSE-002`: image version policy; untagged images and explicit `latest` are warnings, digests and explicit version tags pass, and variables or build-only services are `NOT_CHECKED`.
3. `COMPOSE-003`: privileged containers; explicit `true` fails, explicit `false` passes, and unresolved values are `NOT_CHECKED`.
4. `COMPOSE-004`: container user; root forms fail, explicit non-root users pass, and missing or variable users are `NOT_CHECKED`.
5. `COMPOSE-005`: Docker socket access through short and long volume syntax, including read-only mounts; variable paths that could resolve to a socket are `NOT_CHECKED` rather than an unconditional pass.
6. `COMPOSE-006`: host network isolation; host network, PID, and IPC usage are separate contextual findings rather than a blanket failure.
7. `COMPOSE-007`: published ports; explicit bindings, dynamically assigned host ports, `expose`, IPv6, malformed declarations, and identifiable database/administrative ports are distinguished.
8. `COMPOSE-008`: healthcheck configuration; missing, disabled, `NONE` scalar or list, unresolved disable, malformed, trivial always-successful, inherited, and variable forms are distinguished without claiming runtime success.
9. `COMPOSE-009`: restart policy; supported policies pass, missing or unrecognized values produce contextual warnings, and `always` is not treated as inherently unsuitable.
10. `COMPOSE-010`: risky volume mounts; host root, sensitive directories, named, anonymous, read-only, variable, malformed, and Docker socket mounts are distinguished, with an explicit pass when all evaluated mounts are safe.

Supporting checks are reported separately: `COMPOSE.SUPPORT.FILE_NAME`, `COMPOSE.SUPPORT.SAFE_YAML`, `COMPOSE.SUPPORT.DOCUMENT_COUNT`, `COMPOSE.SUPPORT.IMAGE_OR_BUILD`, and `COMPOSE.SUPPORT.ENVIRONMENT_SECRETS`. Unsafe YAML tags, duplicate keys, recursive keys, excessive aliases, excessive nesting, blank content, and content over 200,000 characters produce `COMPOSE.PARSE_ERROR` without raw parser messages. Environment references with literal fallback defaults fail the narrow secret check; references without literal fallbacks, inheritance, and empty values pass. Environment values and fallback literals are never returned as evidence.

Demonstration fixtures are in `backend/src/test/resources/compose-analysis/`: `fixture-a/compose.yaml` is the corrected comparable configuration and `fixture-b/docker-compose.yml` contains multiple deliberately risky services. Detailed evidence and remaining limitations are documented in that directory's README.

| Requirement | Implementation method | Primary test | Demonstration fixture | Remaining limitation |
|---|---|---|---|---|
| `COMPOSE-001` structure validation | Parsed `services` mapping check in `ComposeAnalysisService` | `missingServicesFailsInsteadOfPassing` | Both fixtures | Override files are not merged. |
| `COMPOSE-002` image version policy | Static image/tag/digest classification | `imageTagsDistinguishDefaultLatestExplicitLatestDigestAndBuilds` | Fixture B (`postgres:latest`), Fixture A (versioned images) | No registry lookup or immutability proof. |
| `COMPOSE-003` privileged containers | Boolean and variable classification | `findingsIncludeRuleMetadataAndSafeEvidence` | Fixture B `api` | Runtime capability behavior is not inspected. |
| `COMPOSE-004` container user | Literal user/group parsing with root variants | `rootUserVariantsProduceFindings` | Fixture B `db`, Fixture A (non-root users) | Image-level `USER` inheritance is not resolved. |
| `COMPOSE-005` Docker socket access | Short/long volume source matching with socket-like variable detection | `variableSocketLikeMountsAreNotCheckedAndConfirmedSocketsStillFail` | Fixture B `api` | Daemon exploitability is not claimed. |
| `COMPOSE-006` host network isolation | `network_mode`, `pid`, and `ipc` checks | `hostNetworkModeIsContextualWarningAndNamespacesAreSeparate` | Fixture B `api`, `worker` | Actual host namespace permissions are not inspected. |
| `COMPOSE-007` published ports | Explicit/dynamic port binding, `expose`, and database-port classification | `publishedPortsDistinguishBindingsDynamicPortsAndExpose`, `singleTokenDatabasePortIsDynamicPublicationNotContainerOnly` | Fixture B | Public reachability and random port allocation are not inferred. |
| `COMPOSE-008` healthcheck configuration | Healthcheck block, test form, disable, and trivial-command classification | `missingAndDisabledHealthchecksAreDistinguished`, `triviallySuccessfulHealthcheckCommandsAreWarned` | Fixture B `worker` | Runtime success and image inheritance are not verified. |
| `COMPOSE-009` restart policy | Literal policy and YAML boolean normalization | `validRestartPoliciesPassAndAlwaysIsNotInherentlyRejected` | Fixture B `worker` | Platform restart outcomes are not evaluated. |
| `COMPOSE-010` risky volume mounts | Short/long volume, bind, named, read-only, variable, and malformed classification | `riskyVolumeMountsDistinguishBindsVolumesAndVariables`, `allSafeVolumeMountsStillEmitPassFinding` | Fixture B `api`, Fixture A `db` | Host paths and mounted contents are not resolved. |

### Static Secret and Credential Detection

Secret detection is implemented in the shared multipart project pipeline. It scans supported text files line by line without executing files, contacting credential providers, validating secrets, or persisting uploaded content. A bounded assignment parser handles quoted keys, multiple assignments on one line, JSON-style objects, legacy Dockerfile `ENV KEY VALUE` syntax, and case-insensitive Dockerfile `ENV`, `ARG`, and `RUN` instructions. Literal `$` passwords and misleading `test`/`your` prefixes are treated as credentials unless an explicit placeholder hint or example filename marks them non-literal. Mixed literal/reference values remain unresolved references rather than literal credentials.

The eight primary rules are:

1. `SECRET-001`: password-like or secret-like key assigned a literal value.
2. `SECRET-002`: recognizable AWS access key identifiers and literal AWS credential assignments.
3. `SECRET-003`: API key or token assignment with a literal value.
4. `SECRET-004`: recognizable GitHub personal access token pattern.
5. `SECRET-005`: PEM private key marker.
6. `SECRET-006`: literal credentials embedded in a supported connection URL.
7. `SECRET-007`: sensitive environment expression with a literal fallback value.
8. `SECRET-008`: literal sensitive assignment in a Dockerfile `ENV`, `ARG`, or `RUN` instruction.

Supported inputs include `.env` variants, `application.properties`, YAML and JSON configuration, Dockerfile variants, Compose files, GitHub Actions workflows, and common Java, JavaScript, TypeScript, Python, and shell sources. Comments, placeholders, empty values, environment references, secret-store references, and runtime lookups are treated as non-literal values. When sensitive references are present, the module reports `SECRET.REFERENCE_NOT_RESOLVED` as `NOT_CHECKED`; a clean supported scan reports `SECRET.SCAN` as `PASS`; no supported files produce `SECRET.NOT_CHECKED`.

No detected or partially exposed credential value is returned in `maskedEvidence`, explanations, limitations, or error messages, including other analyzer findings, metadata, and errors. Findings use category-only evidence such as `password-or-secret (value withheld)`. Compose deduplication is narrow: only an assignment actually covered by `COMPOSE.SUPPORT.ENVIRONMENT_SECRETS` is suppressed as an assignment finding; literal AWS identifiers, GitHub tokens, PEM markers, connection URLs, and fallback defaults remain reportable.

Processing is bounded to 512,000 characters per file, 10,000 lines, 2,000 characters per line, and 40 findings per file. Reaching a limit keeps earlier findings and produces `SECRET.LIMIT` as `NOT_CHECKED` with incomplete coverage rather than claiming a complete scan. Dockerfile literal-secret remediation recommends BuildKit secret mounts. Static detection does not prove that a credential is valid or active, does not resolve references, and does not imply production readiness. Comparable fixtures are in `backend/src/test/resources/secret-detection/risky/`, `backend/src/test/resources/secret-detection/corrected/`, and `backend/src/test/resources/secret-detection/regression/`.

### Static Environment Configuration Analysis

The multipart endpoint runs the `ENVIRONMENT` module on `.env` and `.env.*` variants, named `*.env` files, Compose service `environment` and `env_file` entries, Dockerfile `ENV`/`ARG` and simple references, Spring `application*.properties` and `application*.yml`/`.yaml`, and common Java, JavaScript, TypeScript, and Python environment lookups.

| Rule | Check |
|---|---|
| `ENV-001` | Malformed dotenv assignments or quoting. |
| `ENV-002` | Environment references without a default or a matching uploaded declaration. |
| `ENV-003` | Empty declarations for references requiring a non-empty value. |
| `ENV-004` | Drift between a dotenv file and its adjacent `.example` counterpart. |
| `ENV-005` | Missing required Compose `env_file` uploads; optional, dynamic, and unreadable targets are distinguished. |
| `ENV-006` | Duplicate declarations within one dotenv file. |
| `ENV-007` | Plain, explicitly required, defaulted, and unresolved expressions. |
| `ENV-008` | Invalid dotenv variable names. |

Lookups use uploaded declarations with directory and simple profile scoping. Example files and Compose container assignments do not establish interpolation inputs. The module resolves `env_file` paths lexically against the upload inventory; it never reads host environment variables or host files, executes uploaded content, calls external services, or persists uploads. Findings use category-only evidence and withhold values, defaults, custom error text, and parser input. Unsupported input, parse failures, and limits leave coverage explicitly incomplete. See [API rules](api/api-design.md#24-project-file-upload-analysis-implemented) and [Task 5 verification](evidence/task-05/README.md).

### Static Ignore File Analysis

`IGNORE` evaluates UTF-8 root and nested `.gitignore`, context-root `.dockerignore`, and `<Dockerfile>.dockerignore` files against uploaded paths and representative probes. Git patterns are scoped to their ignore file's directory and cannot reopen a descendant of an excluded parent unless the parent is included first. Docker patterns are scoped to the build context, apply to paths and their parents, and honor a supplied Dockerfile-specific policy ahead of the context-root policy.

| Rule | Check |
|---|---|
| `IGNORE-001` | Root and nested Git ignore policy availability and syntax. |
| `IGNORE-002` | Local Docker build context and effective ignore policy selection. |
| `IGNORE-003` | Sensitive-path candidates that remain included. |
| `IGNORE-004` | Dependency and generated-output paths that remain included. |
| `IGNORE-005` | Local artifacts or Docker repository metadata that remain included. |
| `IGNORE-006` | Relevant project sources, manifests, or literal Docker inputs excluded by the policy. |

Matching is bounded and uses uploaded data only. Unsupported syntax, missing policies, ambiguous contexts, and limits produce `NOT_CHECKED` findings. Evidence withholds pattern text, evaluated path values, and parser details. A passing result applies to the evaluated paths; it does not establish what Git tracks or what a real Docker build will receive. See the [API rules](api/api-design.md#24-project-file-upload-analysis-implemented) and [Task 6 verification](evidence/task-06/README.md).

### Static Spring Boot Configuration Analysis

`SPRING_CONFIG` evaluates explicit production settings in uploaded `application.properties`, `application.yml`/`.yaml`, and their profile-specific variants. It groups files by upload directory, evaluates `prod` and `production` separately, and applies later relevant documents within a file before overlaying profile-specific files on base files. Development profiles and `src/test/` files do not establish production coverage.

| Rule | Check |
|---|---|
| `SPRING-001` | Usable, supported production configuration. |
| `SPRING-002` | Wildcard or sensitive Actuator web exposure. |
| `SPRING-003` | An explicitly enabled H2 development console. |
| `SPRING-004` | Detailed errors, stack traces, or exception information in responses. |
| `SPRING-005` | Verbose production logging and SQL logging. |
| `SPRING-006` | Automatic schema mutations, including destructive creation modes. |
| `SPRING-007` | Explicitly disabled HttpOnly or Secure servlet session cookies. |

The analyzer does not load Spring runtime configuration, follow imports, or resolve placeholders. Unresolved or conflicting settings are reported as `NOT_CHECKED`. Findings keep the uploaded file and source line without returning configuration values. See the [API rules](api/api-design.md#24-project-file-upload-analysis-implemented) and [Task 7 verification](evidence/task-07/README.md).

### Dependency Manifest Static Analysis

`DEPENDENCIES` evaluates uploaded `pom.xml`, `package.json`, and `package-lock.json` files. Files are grouped by parent directory so separate Maven and npm projects are compared only with manifests and lockfiles uploaded beside them. Supported npm groups are `dependencies`, `devDependencies`, `optionalDependencies`, and `peerDependencies`. Lockfile versions 1, 2, and 3 are read for supported direct-dependency comparison; version 4 and unknown versions are `NOT_CHECKED`.

| Rule | Check |
|---|---|
| `DEP-001` | Supported manifest or lockfile structure. Malformed input fails; unreadable, unsupported, or over-limit input is `NOT_CHECKED`. |
| `DEP-002` | Adjacent npm lockfile availability for a manifest with direct dependencies. |
| `DEP-003` | npm manifest and lockfile consistency for root identity, direct declarations, and locked versions. |
| `DEP-004` | Direct npm version reproducibility. A consistent lockfile pins floating ranges; an absent or inconsistent lockfile warns when floating declarations are present. |
| `DEP-005` | Direct Maven `SNAPSHOT` versions, including versions resolved from local dependency management. |
| `DEP-006` | Direct Maven dynamic selectors, wildcards, ranges, `LATEST`, and `RELEASE`. |
| `DEP-007` | Direct Maven version availability. A missing version with no local management fails; possible parent-POM or imported-BOM management is `NOT_CHECKED`. |
| `DEP-008` | Duplicate or conflicting declarations across supported npm groups or Maven direct and locally managed dependencies. |

Maven property resolution is limited to same-POM properties and project coordinates; `env.*` and other unresolved properties cannot establish a passing check. Parent POMs, imported BOMs, registries, artifacts, and installed dependency graphs are never resolved. npm workspaces, `overrides`, and bundled dependencies make affected checks `NOT_CHECKED` rather than guessing a resolution. Version comparison is offline and handles documented npm SemVer ranges and tags, including prerelease and build metadata rules; unsupported expressions remain `NOT_CHECKED`.

The XML parser disables DOCTYPE declarations, external entities, and external DTD/schema access. JSON parsing is bounded, duplicate dependency-map keys are rejected, and binary or invalid UTF-8 uploads are unsupported. Limits are 512,000 characters per manifest, 32 JSON/XML nesting levels, 40,000 JSON tokens, 12,000 XML elements, 512 declarations per manifest, 2,000 lock entries per lockfile, and 6,000 retained project entries. Findings contain fixed explanations, normalized file/line metadata, and category-only evidence; dependency names, versions, properties, registry URLs, and parser exception text are withheld. See the [API rules](api/api-design.md#24-project-file-upload-analysis-implemented) and [Task 8 verification](evidence/task-08/README.md).

Demonstration fixtures are in `backend/src/test/resources/dependency-analysis/`. The risky fixture reports `DEPENDENCIES=FAIL` with all eight rules present; the corrected fixture passes all eight; the regression fixture covers lockfile drift, legacy and workspace gaps, parent/BOM uncertainty, and malformed input.

### Static Health and Reliability Analysis

`HEALTH_RELIABILITY` evaluates explicit health and reliability settings in uploaded Spring Boot production configuration, Docker Compose services, and Dockerfile healthchecks. It reuses the bounded Spring, Compose, and Dockerfile parsers, executes nothing, performs no host or network access, and withholds raw setting values, commands, and durations from findings.

| Rule | Check |
|---|---|
| `HEALTH-001` | Health endpoint exposure. Explicitly included health endpoints pass; explicit disablement or exclusion warns; absent include settings remain `NOT_CHECKED` rather than assuming framework defaults. |
| `HEALTH-002` | Readiness and liveness probes. Explicit probe enablement or explicit readiness and liveness groups pass; explicit disablement or empty groups warn; platform defaults remain `NOT_CHECKED`. |
| `HEALTH-003` | Health detail and component disclosure. Explicit `never` for both controls passes; unconditional disclosure warns; authorization-dependent disclosure remains `NOT_CHECKED`. |
| `HEALTH-004` | Graceful shutdown. Explicit graceful shutdown with a positive, bounded timeout passes; immediate shutdown warns; a missing or unresolved timeout remains `NOT_CHECKED`. |
| `RELIABILITY-001` | Compose and Dockerfile healthcheck timing. Valid explicit interval, timeout, start period, and retry values pass when internally consistent; invalid durations or timing relationships warn; missing or incomplete timing remains `NOT_CHECKED`. Presence and declaration form stay with `COMPOSE-008` and `DOCKER-008`. |
| `RELIABILITY-002` | Compose health-based startup dependencies. A `service_healthy` target with a usable explicit healthcheck passes; a target with no usable healthcheck warns; non-health conditions and absent targets remain `NOT_CHECKED`. |
| `RELIABILITY-003` | Compose resource constraints. At least one valid CPU, memory, or PID limit passes; missing or invalid limits warn; malformed resource structures remain `NOT_CHECKED`. |

Spring checks use the same profile discovery, directory scoping, conflict handling, and bounded parser as `SPRING_CONFIG`. Compose checks use the restricted data-only Compose parser; no overrides are merged and no container runtime is invoked. Dockerfile checks read `HEALTHCHECK` options as text without executing the test command. Missing, malformed, imported, placeholder, or over-limit input is reported as `NOT_CHECKED`, with `HEALTH_RELIABILITY.PARSE_ERROR` or `HEALTH_RELIABILITY.LIMIT` coverage findings where applicable. The module does not analyze Kubernetes, external monitoring, platform enforcement, or runtime health, and a passing result does not prove that a service is healthy.

Duration checks preserve nanosecond precision: `us` and `ns` are converted to their actual units, ISO values are bounded before conversion, and compound values are checked before multiplying and accumulating. The maximum accepted duration is exactly seven days.

Demonstration fixtures are in `backend/src/test/resources/health-reliability/`. The risky fixture reports warnings for disabled probes, detail disclosure, immediate shutdown, invalid healthcheck timing, a health-based dependency without a usable healthcheck, and missing or invalid resource limits. The corrected fixture passes all seven rules across Spring, Compose, and Dockerfile inputs. The regression fixture remains `NOT_CHECKED` for missing production evidence, imported configuration, and malformed Compose input.

### Health Check

`GET /api/health` reports that the backend is running.

### URL Safety

Website URL checks validate user input and block requests to localhost, private and internal IP addresses, and domains that resolve to those addresses. Redirect targets are revalidated before they are followed. The implementation does not claim complete protection against DNS rebinding because DNS validation alone does not pin the destination IP at connection time.

## Planned Functionality

- Add the remaining analyzers for CI/CD and vulnerability feeds.
- Complete broader frontend and end-to-end validation evidence.
- Prepare and complete AWS deployment.
- Refine the README and final project documentation.

## Project Scope

### In Scope

- Website accessibility and HTTP status checks
- HTTPS verification
- Response-time measurement
- Checks for selected HTTP security headers
- Rule-based Dockerfile analysis
- Rule-based Docker Compose static analysis
- Rule-based static secret and credential detection
- Rule-based dependency manifest analysis
- Rule-based static health and reliability analysis
- Results with explanations and improvement suggestions
- A web interface for submitting URLs, Dockerfile text, and multiple project files
- Deployment on AWS

### Out of Scope

- Penetration testing and advanced security analysis
- Continuous website monitoring
- Kubernetes configuration analysis
- Automatic correction of detected issues
- Execution of uploaded Dockerfiles or Compose files
- Guaranteeing the complete security of an application

For safety, Dockerfile, Compose, and project text content is analyzed without execution. Website URL checks validate user input and block requests to private or internal network addresses, including domains that resolve to these addresses and redirects to internal addresses. Detected credential values are not returned, transmitted to credential providers, or used for authentication.

## Local Development

### Prerequisites

- JDK 17 (`JAVA_HOME` set to that JDK if needed)
- Maven 3.9 or newer
- Node.js 20.19 or later on the 20.x line, or Node.js 22.12 or later, with npm (Vite 8 requirement)
- Access to Maven and npm package registries on first install, or populated local caches
- A modern browser, `curl` for the health check, and writable temporary storage for multipart uploads
- Internet access for testing public website URLs
- Ports 8080 and 5173 available

### Start the Backend

From the project root:

```bash
cd backend
mvn spring-boot:run
```

The backend starts at `http://localhost:8080`.

If Java 17 is not the default JDK, set `JAVA_HOME` to your Java 17 installation before starting Maven.

Verify that the backend is running:

```bash
curl http://localhost:8080/api/health
```

Expected response:

```json
{"service":"shipshape-backend","status":"UP"}
```

### Start the Frontend

In a second terminal, from the project root:

```bash
cd frontend
npm ci
npm run dev
```

The frontend starts at `http://localhost:5173`.

The backend must be running before submitting a check.

### Vite Development Proxy

The Vite development server proxies requests beginning with `/api` to the backend:

```ts
server: {
  port: 5173,
  proxy: {
    '/api': {
      target: 'http://localhost:8080',
      changeOrigin: true,
    },
  },
}
```

The frontend calls `/api/checks/website`, `/api/checks/dockerfile`, and `/api/projects/analyze/files` on port 5173. Vite forwards those requests to port 8080.

### Stop the Local Servers

Press `Ctrl+C` in the frontend terminal running `npm run dev` and in the backend terminal running `mvn spring-boot:run`. Confirm both services have stopped and that ports 5173 and 8080 are free.

## API Endpoints

### `GET /api/health`

Returns the backend health status.

Response:

```json
{
  "service": "shipshape-backend",
  "status": "UP"
}
```

### `POST /api/checks/website`

Accepts a website URL and returns the reachability result and HTTP status code.

Request:

```bash
curl -X POST http://localhost:8080/api/checks/website \
  -H "Content-Type: application/json" \
  -d '{"url":"https://example.com"}'
```

Relevant response fields:

```json
{
  "url": "https://example.com",
  "reachable": true,
  "httpStatusCode": 200
}
```

The complete response also includes `responseTimeMs`, `httpsEnabled`, `securityHeaders`, `overallStatus`, and `findings`.

If the submitted URL is blocked, the backend returns HTTP 400 with a JSON error:

```json
{
  "error": "Host not allowed"
}
```

### `POST /api/checks/dockerfile`

Accepts Dockerfile content as text and returns rule-based static analysis findings.

Request:

```bash
curl -X POST http://localhost:8080/api/checks/dockerfile \
  -H "Content-Type: application/json" \
  -d '{"content":"FROM node:latest\nUSER root\nCOPY . .\n"}'
```

Response fields:

```json
{
  "overallStatus": "WARNING",
  "findings": [
    {
      "name": "Base Image Tag",
      "status": "WARNING",
      "explanation": "At least one FROM instruction explicitly uses the :latest tag.",
      "suggestedAction": "Pin a specific base image version instead of using :latest for reproducible builds."
    }
  ]
}
```

The response contains eight core findings in rule-catalog order: `FROM Instruction`, `Base Image Tag`, `Final Stage User`, `Working Directory`, `Startup Command`, `COPY and ADD Usage`, `Dangerous Permissions`, and `Health Check`. If an instruction keyword is outside the supported subset, the response also includes `Unsupported Syntax` (`NOT_CHECKED`).

Dockerfile content is never executed. The request is rejected with HTTP 400 when the content is missing, blank, or larger than 100,000 characters.

### `POST /api/projects/analyze/files`

The **Project Analysis** tab sends each selected file as a `files` part and an optional `projectName` field. The relative path is sent as the multipart filename. The browser supplies the multipart boundary.

Limits: 200 files, 512,000 bytes per file, and 5,000,000 bytes across all files. Paths must be unique after normalization, at most 500 characters long, and composed of segments of at most 255 characters. Use project-relative paths such as `src/main/resources/application-prod.properties`; empty, absolute, and traversal paths are rejected.

Request:

```bash
curl -X POST http://localhost:8080/api/projects/analyze/files \
  -F "files=@Dockerfile" \
  -F "files=@compose.yaml" \
  -F "files=@package.json" \
  -F "files=@package-lock.json" \
  -F "projectName=demo"
```

Abbreviated response shape (not an observed response):

```json
{
  "source": "MULTIPART_FILES",
  "projectName": "demo",
  "overallStatus": "WARNING",
  "coverageComplete": false,
  "implementedModules": ["DOCKERFILE", "COMPOSE", "SECRETS", "ENVIRONMENT", "IGNORE", "SPRING_CONFIG", "DEPENDENCIES", "HEALTH_RELIABILITY"],
  "incompleteModules": ["ENVIRONMENT", "IGNORE", "SPRING_CONFIG", "HEALTH_RELIABILITY", "CI_CD", "VULNERABILITIES"],
  "notCheckedModules": ["ENVIRONMENT", "IGNORE", "SPRING_CONFIG", "HEALTH_RELIABILITY", "CI_CD", "VULNERABILITIES"],
  "inventory": [
    { "path": "Dockerfile", "type": "DOCKERFILE", "analyzed": true, "analysisStatus": "ANALYZED" },
    { "path": "compose.yaml", "type": "COMPOSE", "analyzed": true, "analysisStatus": "ANALYZED" },
    { "path": "package.json", "type": "PACKAGE_MANIFEST", "analyzed": true, "analysisStatus": "ANALYZED" },
    { "path": "package-lock.json", "type": "PACKAGE_MANIFEST", "analyzed": true, "analysisStatus": "ANALYZED" }
  ]
}
```

The complete response includes standardized findings, per-module summaries, the file inventory, and limitations. With `file-size-threshold=0B`, the servlet container can spool nonempty multipart parts to temporary disk storage immediately. The application reads uploaded bytes only for the request and does not persist them.

## Verification Scenarios

With both applications running, open `http://localhost:5173` and select a check.

### Browser Project Analysis

Open **Project Analysis**, add the three files from `backend/src/test/resources/health-reliability/corrected/`, and edit the path of `application-prod.properties` to `src/main/resources/application-prod.properties`. Enter an optional project name and select **Analyze Project**. The file inventory should retain the nested path and the `HEALTH_RELIABILITY` module should show `PASS`. Overall coverage remains incomplete; static results do not confirm production readiness. See [Week 7 verification](evidence/week-07/README.md) for the full mixed-module browser fixtures, boundary checks, and screenshots.

### Scenario 1: Public Website

Submit:

```text
https://example.com
```

Expected result:

- The submitted URL is displayed.
- The reachability result is shown as reachable.
- The HTTP status code is displayed as `200`.
- Response time, HTTPS status, security headers, overall status, and findings are displayed.

### Scenario 2: Blocked Private Address

Submit:

```text
http://127.0.0.1/
```

Expected result:

- The backend rejects the request with HTTP 400.
- The frontend displays the error message `Host not allowed`.
- No request is sent to the private address.

### Scenario 3: Valid Dockerfile

Open the Dockerfile Analysis tab and submit:

```dockerfile
FROM node:20-alpine
WORKDIR /app
COPY package.json .
USER node
HEALTHCHECK CMD node -e "process.exit(0)"
CMD ["node", "server.js"]
```

Expected result:

- The overall status is `PASS`.
- The response contains eight findings; evaluated rules return `PASS`.

### Scenario 4: Dockerfile with Warnings

Submit:

```dockerfile
FROM node:latest
USER root
COPY . .
```

Expected result:

- The overall status is `WARNING`.
- The explicit `:latest` tag and root user are reported as warnings.
- The missing working directory, missing startup command, broad copy, and missing health check are reported with their rule-specific severities.
- The Dockerfile is analyzed as text and is not executed.

### Scenario 5: Compose File Through the Project Endpoint

From a directory containing the saved Compose file, submit a controlled multipart request:

```bash
curl -X POST http://localhost:8080/api/projects/analyze/files \
  -F "files=@compose.yaml" \
  -F "projectName=compose-demo"
```

For a file containing `nginx:latest`, `privileged: true`, and `DB_PASSWORD=hunter2`, the expected result is:

- The response contains findings for the Compose rule set.
- `:latest`, privileged mode, host namespaces, the secret-like environment key, and `restart: always` are reported explicitly.
- The fake environment value is not included in explanations or evidence.
- The Compose file is parsed as YAML data and is never executed with Docker Compose.

### Scenario 6: Secret Detection Through the Project Endpoint

From `backend/src/test/resources/secret-detection/risky`, submit the synthetic fixture files:

```bash
curl -X POST http://localhost:8080/api/projects/analyze/files \
  -F "files=@application.properties" \
  -F "files=@.env" \
  -F "files=@Dockerfile" \
  -F "files=@docker-compose.yml" \
  -F "files=@.github/workflows/deploy.yml;filename=.github/workflows/deploy.yml" \
  -F "files=@config/app.py;filename=config/app.py" \
  -F "projectName=task-04-risky"
```

Expected result:

- `SECRETS` is implemented and reports `FAIL`.
- All eight `SECRET-001` through `SECRET-008` rules are present.
- Dockerfile and Compose findings remain present.
- No synthetic credential value appears anywhere in the response.

Repeating the request from `secret-detection/corrected` should report `SECRET.REFERENCE_NOT_RESOLVED` with `SECRETS` as `NOT_CHECKED`, no `SECRET-0*` literal-value rules, and no synthetic credential values.

Submitting the files in `secret-detection/regression/` through the same endpoint should exercise the corrected edge cases: quoted keys, multiple assignments on one line, literal dollar-sign passwords, misleading placeholder prefixes, legacy Dockerfile syntax, BuildKit remediation, mixed literal/reference URLs, Compose pattern preservation, and all eight `SECRET-001` through `SECRET-008` rules. The Task 4.1 live response contained no synthetic credential value.

### Scenario 7: Environment Configuration Through the Project Endpoint

Upload the synthetic [risky and corrected projects](backend/src/test/resources/environment-analysis/README.md) using the [Task 5 reproduction command](evidence/task-05/README.md#live-reproduction). Preserve nested multipart filenames, such as `config/app.env`. The live risky project returned `FAIL` for `ENVIRONMENT` (28 module findings); the corrected project returned `WARNING` (19 module findings) because one externally supplied variable still needs deployment verification. Both returned HTTP 200 and omitted fixture values, defaults, and custom error messages.

### Scenario 8: Ignore Files Through the Project Endpoint

Upload the [risky and corrected projects](backend/src/test/resources/ignore-analysis/README.md) using the [Task 6 reproduction command](evidence/task-06/README.md#live-reproduction). Both use the Dockerfile-specific policy. The risky project reports `IGNORE=FAIL` because a sensitive candidate remains in the Docker context; the corrected project has no ignore warnings or failures. Its nested source scope still has no applicable dependency/output paths to check.

### Scenario 9: Spring Boot Configuration Through the Project Endpoint

Use the [Task 7 reproduction command](evidence/task-07/README.md#live-reproduction) to upload the [risky and corrected projects](backend/src/test/resources/spring-config-analysis/README.md). The risky fixture reports `SPRING_CONFIG=FAIL` for destructive schema configuration and warns on other production settings. The corrected production overlay passes all seven evaluated checks even though the development file still contains development settings. The regression fixture reports `NOT_CHECKED` for conflicting, unresolved, imported, or malformed inputs.

### Scenario 10: Dependency Manifests Through the Project Endpoint

Use the [Task 8 reproduction command](evidence/task-08/README.md#live-reproduction) to upload the [risky, corrected, and regression projects](backend/src/test/resources/dependency-analysis/README.md). Preserve nested multipart filenames such as `inconsistent/package.json`. The risky fixture reports `DEPENDENCIES=FAIL` with all eight rules present; the corrected fixture passes all eight; the regression fixture covers lockfile drift, legacy and workspace gaps, parent/BOM uncertainty, and malformed input. Responses omit fixture dependency names and versions.

### Scenario 11: Health and Reliability Through the Project Endpoint

Use the [Task 9 reproduction command](evidence/task-09/README.md#live-reproduction) to upload the [risky, corrected, and regression projects](backend/src/test/resources/health-reliability/). The risky fixture reports `HEALTH_RELIABILITY=WARNING` for disabled probes, health detail disclosure, immediate shutdown, invalid healthcheck timing, a health-based dependency without a usable healthcheck, and missing or invalid resource limits. The corrected fixture reports `HEALTH_RELIABILITY=PASS` for all seven rules. The regression fixture reports `NOT_CHECKED` for missing production evidence, imported configuration, and malformed Compose input. Responses omit configuration values, healthcheck commands, and durations.

## Testing and Build Commands

### Backend Tests

From the project root:

```bash
cd backend
mvn test
```

The current verification run recorded:

```text
Tests run: 335, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

### Frontend Build

From the project root:

```bash
cd frontend
npm run build
```

This runs the TypeScript check and the Vite production build. The current implementation builds successfully.

## Limitations

- Dockerfile analysis is static and rule-based. It does not build an image, run a container, execute Dockerfile instructions, check registry state, parse `.dockerignore` rules, or provide a complete security audit.
- The Dockerfile analyzer covers the eight documented rules and does not evaluate every Dockerfile best practice.
- Compose analysis parses each file independently. Environment analysis checks whether a relative `env_file` exists in the uploads; it does not resolve Compose overrides or runtime interpolation.
- Dockerfile, Compose, secret, environment, ignore-file, Spring Boot configuration, dependency manifest, and health/reliability analysis are implemented in the shared project pipeline; CI/CD and vulnerability feeds are reported as `NOT_CHECKED`.
- Dependency analysis does not resolve parent POMs, external BOMs, registries, installed packages, lockfile version 4, npm workspaces, `overrides`, or bundled dependencies. It compares uploaded direct declarations and supported lock metadata only.
- Static secret detection does not validate credentials, resolve references, parse every structured format, or prove that a project is production-ready.
- Static environment analysis does not reproduce full framework, shell, Docker build, or runtime configuration semantics or inspect external secret stores. Spring-specific production policy is assessed by `SPRING_CONFIG`.
- Ignore-file analysis does not read Git tracking state, global excludes, or host files. It supports case-sensitive matching and a documented subset of Git/Docker patterns and local build contexts. It does not infer which descendants of a directory copy are individually needed.
- Spring Boot configuration analysis does not reconstruct arbitrary configuration locations, framework defaults, runtime profiles, or deployment access controls. It evaluates supported supplied production candidates only.
- Health and reliability analysis is static. It does not execute healthchecks, verify runtime health or readiness, enforce container resource limits, resolve Kubernetes or platform probes, or inspect external monitoring. Framework and container-runtime defaults are not treated as explicit configuration.
- ZIP input, GitHub repository input, and project upload UI are not implemented.
- AWS deployment is not completed, and the application is not publicly deployed.
- The frontend currently relies on the Vite development proxy and requires the backend to be running locally.
- Frontend automated tests are not implemented yet.
- Complete protection against DNS rebinding is not claimed because DNS validation alone does not guarantee connection-time IP pinning.

## Development Plan

| **Week** | **Planned Work** |
|---|---|
| Week 1 | Project definition and initial research |
| Week 2 | Requirements analysis and GitHub issue planning |
| Week 3 | System architecture, API design, and project structure |
| Week 4 | First working prototype with website reachability and HTTP status checks |
| Week 5 | Website readiness details and rule-based Dockerfile static analysis |
| Week 6 | Testing, validation evidence, and integration refinements |
| Week 7 | Reproducibility and deployment preparation |
| Week 8 | Report completion, README refinement, and AWS deployment preparation |
| Week 9 | AWS deployment, final demonstration, and presentation |

The plan may be adjusted as development progresses. The Week 5 website and Dockerfile work, Task 3 Compose analysis, Task 4 static secret detection, Task 5 environment analysis, Task 6 ignore-file analysis, Task 7 Spring Boot configuration analysis, Task 8 dependency manifest analysis, and Task 9 health/reliability analysis are implemented.

## GitHub Issues

The main development tasks are tracked through GitHub Issues:

- [Implement Website Accessibility and HTTPS Checks](https://github.com/ibrahim-cn/ShipShape/issues/1)
- [Add Response Time and Security Header Analysis](https://github.com/ibrahim-cn/ShipShape/issues/2)
- [Implement Rule-Based Dockerfile Analysis](https://github.com/ibrahim-cn/ShipShape/issues/3)

Issue status is maintained on GitHub and is not restated here.

## References

- [Docker Documentation – Building Best Practices](https://docs.docker.com/build/building/best-practices/)
- [OWASP Secure Headers Project](https://owasp.org/projects/secure-headers-project)
