# ShipShape – API Design

## 1. Overview

ShipShape uses a REST API to connect the React and TypeScript frontend with the Java Spring Boot backend.

The backend implements health, website readiness, static Dockerfile analysis, and multipart project analysis for selected files or a ZIP. Website checks distinguish receiving a response from a successful target status. The project analysis pipeline runs Dockerfile, Compose, secret, environment, ignore-file, Spring Boot configuration, dependency manifest, health/reliability, CI/CD and dependency advisory analyzers. Advisory lookup requires explicit operator opt-in and an approved package allowlist.

The implemented check and project analysis APIs return structured findings with `PASS`, `WARNING`, `FAIL`, `NOT_CHECKED`, `NOT_APPLICABLE`, or `ERROR` statuses, rule-specific severities, explanations, and suggested actions where applicable. Incomplete coverage is reported explicitly and is never represented as an overall `PASS`.

### Endpoint Summary

| Method | Path | Status |
|---|---|---|
| `GET` | `/api/health` | Implemented |
| `POST` | `/api/checks/website` | Implemented |
| `POST` | `/api/checks/dockerfile` | Implemented |
| `POST` | `/api/projects/analyze/files` | Implemented |
| `POST` | `/api/projects/analyze/zip` | Implemented |

The endpoints do not use a version prefix. The API returns JSON error envelopes with a safe `error` string for handled failures. Framework errors preserve their HTTP status (for example `404`, `405` and `415`). Servlet multipart size rejection is `413`; application input validation remains `400`, capacity rejection is `503`, and unexpected internal failures are `500`.

## 2. API Endpoints

### 2.1 Health Check (Implemented)

**Endpoint:** `GET /api/health`

**Purpose:** Reports that the backend service is running.

**Request Body:** None.

**Response:**

```json
{
  "service": "shipshape-backend",
  "status": "UP"
}
```

**Status Codes:**

- `200 OK`: The backend is running.

### 2.2 Website Readiness Check (Implemented)

**Endpoint:** `POST /api/checks/website`

**Content Type:** `application/json`

**Purpose:** Checks whether a submitted website is reachable and evaluates its basic readiness.

**Request Body:**

```json
{
  "url": "https://example.com"
}
```

**Request Fields:**

| Field | Type | Required | Description |
|---|---|---|---|
| `url` | string | Yes | The public website URL to check. Only `http` and `https` URLs are accepted. |

**Processing:**

- Validate the submitted URL before making a request.
- Accept only `http` and `https` schemes.
- Reject URLs that contain credentials.
- Block localhost, private IP addresses, link-local addresses, and other internal or reserved destinations.
- Resolve each destination once per hop. Reject the entire answer if any address is non-public, including mixed public and private results.
- Follow redirects manually and revalidate each redirect target.
- Allow up to five redirects and reject redirect loops.
- Use a single monotonic 10-second deadline for DNS, TCP, TLS, response headers, and redirects. Cap the connect, TLS handshake, and response I/O timeouts by the remaining budget. Cancel the active socket on deadline and reject late DNS results or responses.
- Send an HTTP `GET` on a direct socket pinned to a validated address. Preserve the URL hostname for HTTP, HTTPS certificate and hostname verification, and SNI.
- Read status and required headers with the 8,192-character line and 100-header parser constraints, then close without draining the body.
- Check whether the website is reachable and record the HTTP status code.
- Measure response time.
- Check HTTPS usage.
- Inspect the `Strict-Transport-Security`, `Content-Security-Policy`, and `X-Content-Type-Options` response headers.
- Handle timeouts and invalid responses gracefully.

**Reachability Definition:**

A website is reported as reachable when a final HTTP response was received. Target `4xx` and `5xx` responses still have `reachable: true`, with a separate `FAIL` HTTP-status finding. A redirect without a usable `Location` is not followed and is reported separately as a status warning. Invalid targets and transport errors use the API error envelope.

**Response Fields:**

| Field | Type | Description |
|---|---|---|
| `url` | string | The URL submitted in the request. |
| `reachable` | boolean | Whether a final HTTP response was received, independent of its status. |
| `httpStatusCode` | integer or null | The HTTP status code returned by the target server. |
| `responseTimeMs` | integer or null | Elapsed milliseconds through the final response headers, including DNS and redirects. |
| `submittedUrlScheme` | string | Scheme of the submitted URL. |
| `finalUrlScheme` | string | Scheme of the final response URL. |
| `httpsEnabled` | boolean | Whether the final connection uses HTTPS. |
| `securityHeaders` | array | Results for the selected security headers. |
| `overallStatus` | string | The combined result: `PASS`, `WARNING`, or `FAIL`. |
| `findings` | array | Individual findings with status, explanation, and suggested action. |

**Security Header Fields:**

| Field | Type | Description |
|---|---|---|
| `headerName` | string | The inspected header name. |
| `present` | boolean | Whether the header was present in the response. |
| `value` | string or null | The first header value when present; otherwise `null`. |

**Finding Fields:**

| Field | Type | Description |
|---|---|---|
| `name` | string | The name of the check. |
| `status` | string | `PASS`, `WARNING`, or `FAIL`. |
| `explanation` | string | A short explanation of the result. |
| `suggestedAction` | string | A suggested action or confirmation that no action is required. |

**Example Response:**

The following example is illustrative. Actual values depend on the submitted URL and the target server's response.

```json
{
  "url": "https://example.com",
  "reachable": true,
  "httpStatusCode": 200,
  "responseTimeMs": 381,
  "httpsEnabled": true,
  "securityHeaders": [
    {
      "headerName": "Strict-Transport-Security",
      "present": false,
      "value": null
    },
    {
      "headerName": "Content-Security-Policy",
      "present": false,
      "value": null
    },
    {
      "headerName": "X-Content-Type-Options",
      "present": false,
      "value": null
    }
  ],
  "overallStatus": "WARNING",
  "findings": [
    {
      "name": "Reachability",
      "status": "PASS",
      "explanation": "The website responded successfully.",
      "suggestedAction": "No action required."
    },
    {
      "name": "HTTPS",
      "status": "PASS",
      "explanation": "The website uses HTTPS.",
      "suggestedAction": "No action required."
    },
    {
      "name": "Response Time",
      "status": "PASS",
      "explanation": "Response time is within acceptable range.",
      "suggestedAction": "No action required."
    },
    {
      "name": "Strict-Transport-Security",
      "status": "WARNING",
      "explanation": "Strict-Transport-Security header is missing.",
      "suggestedAction": "Consider adding this security header for better protection."
    },
    {
      "name": "Content-Security-Policy",
      "status": "WARNING",
      "explanation": "Content-Security-Policy header is missing.",
      "suggestedAction": "Consider adding this security header for better protection."
    },
    {
      "name": "X-Content-Type-Options",
      "status": "WARNING",
      "explanation": "X-Content-Type-Options header is missing.",
      "suggestedAction": "Consider adding this security header for better protection."
    }
  ]
}
```

**Status Codes:**

- `200 OK`: The check received a final HTTP response. Target `4xx` or `5xx` responses still have `reachable: true`; `httpStatusCode` contains the target status and the HTTP-status finding fails.
- `400 Bad Request`: The URL is missing, malformed, has an invalid host, uses an unsupported scheme, contains credentials, is blocked, times out, or cannot be requested successfully.
- `503 Service Unavailable`: The fixed website worker pool is saturated or unavailable. The response retains the `{"error":"..."}` shape. A timed-out native lookup still occupies its worker until it exits.

### 2.3 Dockerfile Analysis (Implemented)

**Endpoint:** `POST /api/checks/dockerfile`

**Content Type:** `application/json`

**Purpose:** Analyzes submitted Dockerfile content using predefined static rules.

**Request Body:**

```json
{
  "content": "FROM node:latest\nUSER root\nCOPY . .\n"
}
```

**Request Fields:**

| Field | Type | Required | Description |
|---|---|---|---|
| `content` | string | Yes | Dockerfile text to analyze. The maximum accepted length is 100,000 characters. |

**Processing:**

- Reject content that is null, blank, or larger than 100,000 characters.
- Parse the content as text without executing any instruction.
- Ignore blank lines, full-line comments, and blank or comment lines inside backslash continuations.
- Handle leading whitespace, case-insensitive instruction names, CRLF line endings, and backslash line continuations.
- Treat unescaped `$NAME` and `${NAME}` references as unresolved. An escaped `\$` remains a literal character.
- Skip detected heredocs, including quoted, escaped, tab-stripping, and multiple delimiters. Emit `DOCKER.SYNTAX` as `NOT_CHECKED`; a detected malformed or unterminated heredoc stops further instruction parsing. This is a bounded text scan, not a shell or BuildKit parser.
- Parse `COPY`/`ADD` flags and operand forms for broad-context detection. Stage-to-stage `--from` copies are excluded from build-context checks.
- Treat `USER root` and all-zero numeric user IDs, including zero-padded forms, as root.
- Detect explicit broad `chmod` and `COPY`/`ADD` `--chmod` patterns segment by segment, including recursive, symbolic `+rwx`, and `ugo+rwx` forms. Arbitrary shell text is not interpreted.
- Treat a bare `HEALTHCHECK CMD` as a warning rather than a passing health check.
- Build a final-stage chain by following `FROM <earlier-stage-alias>` references; unrelated earlier stages are not treated as inherited configuration.
- Return one finding for each of the eight core rules and an aggregate overall status.
- Append one Unsupported Syntax finding when a heredoc is skipped or an instruction keyword is outside the supported subset.
- Return evidence only as `KEYWORD [line N]`. Instruction arguments are never returned.

**Static Analysis Rules:**

| Rule ID | Name | Result logic | Severity |
|---|---|---|---|
| `DOCKER-001` | FROM Instruction | Missing or unreadable base reference produces `FAIL`; a readable base reference passes a limited structural check. | `HIGH` on `FAIL`, `INFO` on `PASS` |
| `DOCKER-002` | Base Image Tag | Explicit `:latest` or a missing tag produces `WARNING`; unescaped `$NAME`/`${NAME}` references produce `NOT_CHECKED`; digest, explicit version, `scratch`, and stage-alias references pass with limitations. No registry lookup is performed. | `MEDIUM` on latest/missing tag, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `DOCKER-003` | Final Stage User | `USER root` or an all-zero numeric UID, including zero-padded forms such as `00`, in the final-stage chain produces `WARNING`; a literal non-root user passes; missing or unresolved variable users produce `NOT_CHECKED`. | `HIGH` on root, `MEDIUM` when user is absent, `LOW` when a user value is unresolved, `INFO` on pass |
| `DOCKER-004` | Working Directory | An explicit `WORKDIR` in the final-stage chain passes; missing `WORKDIR` produces `WARNING`. | `LOW` on warning |
| `DOCKER-005` | Startup Command | An explicit `CMD` or `ENTRYPOINT` in the final-stage chain passes; missing explicit command produces `WARNING`. | `LOW` on warning |
| `DOCKER-006` | COPY and ADD Usage | Remote `ADD` produces `WARNING`; a broad build-context source (`.` or `./`) in `COPY`, including flagged, JSON, shell-quoted, and multiple-source forms, produces `WARNING` without `.dockerignore`; archive/other `ADD` produces `WARNING`; `COPY` or no file transfer passes. `--from` stage copies are excluded. The presence of `.dockerignore` is detected but its rules are not parsed. | `MEDIUM` on remote `ADD`, `LOW` on other warnings |
| `DOCKER-007` | Dangerous Permissions | Recognized `chmod` commands or leading `COPY`/`ADD` `--chmod=` flags with broad modes (e.g. `777`, `0777`, `4777`, `+rwx`, `a+rwx`, `ugo+rwx`) produce `WARNING`. The scan handles common command boundaries, assignments and options; nested shell scripts are not interpreted. | `HIGH` on warning |
| `DOCKER-008` | Health Check | An explicit `HEALTHCHECK CMD` with a command in the final-stage chain passes the static form check. A bare `HEALTHCHECK CMD`, missing, empty, disabled (`NONE`), or unrecognized declarations produce `WARNING`; without a `FROM` stage the result is `NOT_CHECKED`. Runtime effectiveness and base-image inheritance are not verified. | `MEDIUM` for `NONE`, `LOW` on other warnings or `NOT_CHECKED`, `INFO` on pass |
| `DOCKER.SYNTAX` | Unsupported Syntax | Unknown instruction keywords and detected heredocs produce `NOT_CHECKED`. A detected malformed or unterminated heredoc stops further instruction parsing. | `LOW` |

The rules do not produce arbitrary readiness scores. A version tag is not claimed to be immutable, a missing `USER` is not claimed to be definite root execution, and a missing explicit startup command is not claimed to prove the image cannot start.

**Finding Fields:**

| Field | Type | Description |
|---|---|---|
| `ruleId` | string | Stable rule identifier. |
| `category` | string | Currently `DOCKERFILE`. |
| `name` | string | Human-readable rule name. |
| `status` | string | `PASS`, `WARNING`, `FAIL`, `NOT_CHECKED`, `NOT_APPLICABLE`, or `ERROR`. |
| `severity` | string | `INFO`, `LOW`, `MEDIUM`, or `HIGH`; independent from `status`. |
| `explanation` | string | Short explanation of the result. |
| `suggestedAction` | string | Suggested action. |
| `recommendation` | string | Recommendation text for display. |
| `filePath` | string or null | Submitted file path when available. |
| `lineNumber` | integer or null | Physical line number where available. |
| `maskedEvidence` | string or null | Safe evidence such as `FROM [line 1]`. |
| `limitations` | array | Explicit limits of the static rule. |

**Response Fields:**

| Field | Type | Description |
|---|---|---|
| `overallStatus` | string | Aggregate result using the precedence defined in Section 3. |
| `findings` | array | Eight core findings (`DOCKER-001` through `DOCKER-008`) in rule-catalog order, followed by `DOCKER.SYNTAX` only when applicable. |

**Example Response:**

```json
{
  "overallStatus": "WARNING",
  "findings": [
    {
      "ruleId": "DOCKER-001",
      "category": "DOCKERFILE",
      "name": "FROM Instruction",
      "status": "PASS",
      "severity": "INFO",
      "explanation": "A FROM instruction with a readable base reference was found.",
      "suggestedAction": "No action required for this structural rule.",
      "recommendation": "No action required for this structural rule.",
      "filePath": null,
      "lineNumber": 1,
      "maskedEvidence": "FROM [line 1]",
      "limitations": ["Dockerfile instructions are parsed as text; no image build, container execution, shell command, or network lookup is performed."]
    },
    {
      "ruleId": "DOCKER-002",
      "category": "DOCKERFILE",
      "name": "Base Image Tag",
      "status": "WARNING",
      "severity": "MEDIUM",
      "explanation": "At least one FROM instruction explicitly uses the :latest tag.",
      "suggestedAction": "Pin a specific version or digest instead of :latest for reproducible builds.",
      "recommendation": "Pin a specific version or digest instead of :latest for reproducible builds.",
      "filePath": null,
      "lineNumber": 1,
      "maskedEvidence": "FROM [line 1]",
      "limitations": ["No registry lookup was performed; a tag does not guarantee an immutable image."]
    }
  ]
}
```

The abbreviated example shows the field shape; a real response includes all eight core findings and may include the optional Unsupported Syntax finding.

**Status Codes:**

- `200 OK`: The Dockerfile text was parsed and analyzed. The response status may be `PASS`, `WARNING`, `FAIL`, or `NOT_CHECKED`.
- `400 Bad Request`: The content is missing, blank, or larger than 100,000 characters.

**Security Requirement:** Dockerfile content is analyzed as text. It is never executed, and the backend does not invoke Docker, containers, shell commands, external services, or AI services for this analysis. Evidence does not include instruction arguments, URLs, credentials, environment values, or shell command text.

### 2.4 Project File Upload Analysis (Implemented)

**Endpoint:** `POST /api/projects/analyze/files`

**Content Type:** `multipart/form-data`

**Purpose:** Accepts individual project files, builds a shared project context, classifies the files, and runs Dockerfile, Compose, secret, environment, ignore-file, Spring Boot configuration, dependency manifest, and health/reliability analyzers through a common pipeline.

**Request Parts and Fields:**

| Name | Type | Required | Description |
|---|---|---|---|
| `files` | multipart file array | Yes | One or more text-based project files. Each part must use the field name `files`. |
| `projectName` | form field | No | Optional display name. Defaults to `uploaded-project` and is limited to 120 characters. |

**Processing:**

- Reject requests with no files, more than 200 files, duplicate paths, or unsafe paths.
- Normalize Windows separators and leading `./`. Relative paths are limited to 500 characters and each segment to 255. Reject absolute or drive-letter paths, `.` and `..` segments, blank segments, and control characters.
- Limit each file to 512,000 bytes and the sum of file bytes to 5,000,000 bytes.
- Spring multipart limits are `max-file-size=1MB`, `max-request-size=10MB`, and `file-size-threshold=0B`. Embedded Tomcat allows 201 parts for 200 files and the optional project name, with a 2 KB per-part header limit to accommodate long UTF-8 paths. Requests exceeding a servlet limit can return a generic HTTP 400 before application validation.
- Decode files as UTF-8 text. Files that cannot be decoded, or that contain NUL bytes, are classified as `UNSUPPORTED` and are not analyzed.
- Classify files as `DOCKERFILE`, `COMPOSE`, `PACKAGE_MANIFEST`, `CI_CONFIG`, `CONFIG`, `IGNORE_CONFIG`, `SOURCE`, `OTHER`, or `UNSUPPORTED`. Text `.gitignore`, `.dockerignore`, and Dockerfile-specific ignore uploads are classified as `IGNORE_CONFIG` before Dockerfile name checks.
- Run each registered module's analysis and inventory callback as one isolated job in a fixed order. Exceptions produce a sanitized `ANALYZER.ERROR` finding; incomplete results from the failed job are discarded.
- After input materialization, enforce the shared project deadline and individual module deadlines, including queue time. A timed-out, cancelled, unavailable, or empty module is `NOT_CHECKED`, with explicit incomplete coverage. Continue other modules within the remaining project budget and executor capacity.
- By default, use 4 workers, 4 queue slots, a 2,000 ms module budget, and a 10,000 ms project analysis budget. These limits are configurable. Cancellation interrupts a running worker; its upload permit is retained until it actually exits. The project deadline excludes multipart ingestion, input materialization, and HTTP response serialization.
- Add explicit `NOT_CHECKED` findings for all unimplemented analysis categories.
- Report missing Dockerfile or Compose input as `NOT_CHECKED` instead of `PASS` or `NOT_APPLICABLE`.
- Precheck each project Dockerfile before analysis. Blank or whitespace-only content emits `DOCKERFILE.EMPTY` (`FAIL`, `HIGH`); content over 100,000 characters emits `DOCKERFILE.LIMIT` (`NOT_CHECKED`, `LOW`); unexpected analyzer failures emit `DOCKERFILE.ERROR`. These files are marked `PARSE_ERROR` in the inventory and force the module into `incompleteModules`, while other Dockerfiles continue to be analyzed.
- Report unsupported or non-analyzable input as `NOT_CHECKED` instead of `PASS` or `NOT_APPLICABLE`.
- Return one standardized finding per rule result with `ruleId`, `category`, `name`, `status`, `severity`, `explanation`, `suggestedAction`, `recommendation`, `filePath`, `lineNumber`, `maskedEvidence`, `serviceIdentifier`, and `limitations`.
- Analyze Dockerfile files as text and never execute uploaded files, Docker instructions, shell commands, or build tools.
- Parse Compose files as YAML data with a restricted SnakeYAML configuration; never invoke Docker Compose, container runtimes, network lookups, or host file resolution.
- Scan supported text files with bounded line-based static secret rules; do not authenticate with, validate, transmit, or persist detected credential values.
- Classify `.env`, `.env.*`, and `*.env` text files as `CONFIG`. Check relative Compose `env_file` targets using only the uploaded filenames; preserve the relative path in each multipart `filename` parameter.
- Parse quoted keys, multiple assignments on one line, JSON-style objects, and legacy Dockerfile `ENV KEY VALUE` syntax; Dockerfile `ENV`, `ARG`, and `RUN` instructions are case-insensitive.
- Treat comments, explicit or example-file placeholders, empty values, environment references, secret-store references, runtime lookups, and mixed literal/reference values as non-literal or unresolved values; literal dollar-sign and misleading `test`/`your` prefixes remain literal credentials.
- Keep Compose environment assignment findings in `COMPOSE.SUPPORT.ENVIRONMENT_SECRETS`; only covered assignments are deduplicated, while raw token, key, private-key, URL-credential, and fallback patterns are still reported by the secret detector.
- Never include raw or partially exposed credential values in `maskedEvidence`, explanations, limitations, or error messages.
- Parse uploaded `pom.xml`, `package.json`, `package-lock.json`, and `npm-shrinkwrap.json` files with constrained XML/JSON readers; compare npm manifests only with supported lockfiles uploaded beside them.
- Keep dependency names, versions, properties, registry URLs, and parser details out of findings and error messages.
- Evaluate health and reliability settings as bounded static data; never execute healthcheck commands, inspect runtime health, enforce resource limits, or return raw configuration values, commands, or durations.

**Compose Static Analysis Rules:**

| Rule ID | Name | Result logic | Severity |
|---|---|---|---|
| `COMPOSE-001` | Compose Structure Validation | A non-empty string-keyed `services` mapping passes; a missing or invalid mapping fails and stops deeper rules. | `HIGH` on `FAIL`, `INFO` otherwise |
| `COMPOSE-002` | Image Version Policy | Explicit version tags and valid digests pass; untagged images and explicit `latest` produce `WARNING`; variables, invalid digests, and build-only services are `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `COMPOSE-003` | Privileged Containers | `privileged: true` fails; explicit `false` or absence passes; unresolved values are `NOT_CHECKED`. | `HIGH` on `FAIL`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `COMPOSE-004` | Container User | Root users fail, an explicit root group with a non-root user warns, and explicit non-root users otherwise pass; missing or variable users are `NOT_CHECKED`. | `HIGH` on `FAIL`, `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `COMPOSE-005` | Docker Socket Access | Recognized socket paths in short or long volume syntax fail, including read-only mounts; variable paths that could resolve to a socket are `NOT_CHECKED`; other mounts are handled by `COMPOSE-010` only. | `HIGH` on `FAIL`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `COMPOSE-006` | Host Network Isolation | `network_mode: host`, `pid: host`, and `ipc: host` produce separate contextual `WARNING` findings; unresolved values are `NOT_CHECKED`. | `MEDIUM` on warning, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `COMPOSE-007` | Published Ports | Explicit, loopback, specific-interface, all-interface, IPv6, and long-syntax bindings are distinguished from `expose`; single-token ports and long syntax without `published` produce a dynamic-publication `WARNING`; malformed declarations are `NOT_CHECKED`; no public reachability is inferred. | `HIGH` for broad database/admin ports, `MEDIUM` for other broad or dynamic bindings, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `COMPOSE-008` | Healthcheck Configuration | Valid non-trivial `CMD` and `CMD-SHELL` tests pass; missing tests warn; disabled, scalar or list `NONE`, empty, and malformed tests fail; unresolved disable values, variables, and unsupported forms are `NOT_CHECKED`; trivially successful commands warn; image inheritance is disclosed. | `HIGH` on disabled/`NONE`, `MEDIUM` on malformed or trivial commands, `LOW` on other warnings and `NOT_CHECKED`, `INFO` otherwise |
| `COMPOSE-009` | Restart Policy | `no`, `always`, `unless-stopped`, `on-failure`, and `on-failure:<limit>` pass; missing or unrecognized policies warn; variables are `NOT_CHECKED`; `always` is not inherently rejected. | `LOW` on warning or `NOT_CHECKED`, `INFO` otherwise |
| `COMPOSE-010` | Risky Volume Mounts | Host root and sensitive system directories fail or warn by context; named, anonymous, read-only, and ordinary project binds pass with an explicit finding when all evaluated mounts are safe; variables and malformed declarations are `NOT_CHECKED`; Docker socket findings remain in `COMPOSE-005`. | `HIGH` on host root, `MEDIUM` on other risky binds, `LOW` on `NOT_CHECKED`, `INFO` otherwise |

Supporting findings are reported separately as `COMPOSE.SUPPORT.FILE_NAME`, `COMPOSE.SUPPORT.SAFE_YAML`, `COMPOSE.SUPPORT.DOCUMENT_COUNT`, `COMPOSE.SUPPORT.IMAGE_OR_BUILD`, and `COMPOSE.SUPPORT.ENVIRONMENT_SECRETS`. Parser and missing-input conditions use `COMPOSE.PARSE_ERROR`, `COMPOSE.NOT_CHECKED`, and `COMPOSE.ERROR`. The parser rejects unsafe YAML tags and applies alias, nesting-depth, and document-size limits. Raw parser exception messages, environment values, and environment fallback literals are not included in API responses.

**Static Secret Detection Rules:**

| Rule ID | Name | Result logic | Severity |
|---|---|---|---|
| `SECRET-001` | Hardcoded Password Or Secret | A password-like or secret-like key is assigned a literal value. | `HIGH` |
| `SECRET-002` | AWS Credential | A recognizable AWS access key identifier or literal AWS credential assignment is found. | `HIGH` |
| `SECRET-003` | Hardcoded API Key Or Token | An API key or token key is assigned a literal value. | `HIGH` |
| `SECRET-004` | GitHub Personal Access Token | A recognizable GitHub personal access token pattern is found. | `HIGH` |
| `SECRET-005` | PEM Private Key Material | A PEM private key marker is found in supported text. | `HIGH` |
| `SECRET-006` | Credentials In Connection URL | A supported connection URL contains literal user credentials. | `HIGH` |
| `SECRET-007` | Sensitive Environment Fallback | A sensitive environment expression contains a literal fallback value. | `HIGH` |
| `SECRET-008` | Dockerfile Hardcoded Secret | A Dockerfile `ENV`, `ARG`, or `RUN` instruction assigns a literal sensitive value. | `HIGH` |

Supporting `SECRETS` module findings are `SECRET.NOT_CHECKED`, `SECRET.REFERENCE_NOT_RESOLVED`, `SECRET.SCAN`, `SECRET.LIMIT`, and `SECRET.ERROR`. Supported inputs are `.env` variants, `application.properties`, YAML and JSON configuration, Dockerfile variants, Compose files, GitHub Actions workflows, and common Java, JavaScript, TypeScript, Python, and shell sources. Comments, explicit or example-file placeholders, empty values, environment references, secret-store references, runtime lookups, and mixed literal/reference values are not reported as literal secrets; sensitive references produce `SECRET.REFERENCE_NOT_RESOLVED` as `NOT_CHECKED`. Literal dollar-sign passwords, misleading `test`/`your` prefixes, and multiple literal assignments on one line are reported.

Credential values are never returned. Rule findings use category-only evidence such as `password-or-secret (value withheld)`, and explanations, limitations, errors, metadata, and other analyzer findings contain no raw or partially exposed values. Processing is bounded to 512,000 characters per file, 10,000 lines, 2,000 characters per line, and 40 findings per file; reaching a limit preserves earlier findings and produces `SECRET.LIMIT` as `NOT_CHECKED` with incomplete coverage. Dockerfile literal-secret findings recommend BuildKit secret mounts. Static pattern detection does not prove that a credential is valid or active, does not resolve references, and does not imply production readiness.

**Static Environment Configuration Rules (`ENVIRONMENT`):**

| Rule ID | Check | Status logic |
|---|---|---|
| `ENV-001` | Dotenv structure | Supported assignment syntax passes; malformed lines or quoting warn; missing or empty dotenv input is `NOT_CHECKED`. |
| `ENV-002` | Undeclared reference | A supported reference without a default and without a matching uploaded declaration warns. Matching recognized references pass; no complete reference input is `NOT_CHECKED`. |
| `ENV-003` | Empty required variable | A matching empty declaration fails for `${VAR:?message}`. `${VAR?message}` can be satisfied by a set but empty variable. No matching empty declaration passes when declaration input is available. |
| `ENV-004` | Example consistency | Compare keys in an adjacent pair, such as `.env.example`/`.env` or `.env.prod.example`/`.env.prod`. Matching keys pass; drift warns; missing usable pairs are `NOT_CHECKED`. |
| `ENV-005` | Compose `env_file` | Uploaded text targets and absent optional targets pass; absent required targets fail; dynamic, unsafe, malformed, or binary targets are `NOT_CHECKED`. |
| `ENV-006` | Duplicate declaration | Repeated names in one dotenv file warn; declarations across separate files are not duplicates for this rule. |
| `ENV-007` | Expression classification | Explicitly required and unmatched plain references warn; supported defaults are recognized without returning their values; unresolved expressions are `NOT_CHECKED`. |
| `ENV-008` | Dotenv names | Names must match `[A-Za-z_][A-Za-z0-9_]*`; invalid names warn. |

Recognized syntax includes dotenv comments, `export`, quotes and empty values; Compose environment maps/lists and string/list/`{path, required}` `env_file` forms; common Dockerfile `ENV`/`ARG` declarations; and `System.getenv("VAR")`, `process.env.VAR`/`process.env["VAR"]`, `os.environ["VAR"]`, and `os.getenv("VAR")` as source patterns only. Expression forms include `${VAR}`, `${VAR:-default}`, `${VAR-default}`, `${VAR:?message}`, `${VAR?message}`, and Spring `${VAR:default}`. Simple Spring profile selectors and profile-specific filenames are read as static hints. Matching does not borrow declarations from a sibling directory, different profile, or Compose container values. Examples provide documentation only.

The module reports missing inputs, rejected YAML, truncation, and analyzer errors as `ENVIRONMENT.NOT_CHECKED`, `ENVIRONMENT.PARSE_ERROR`, `ENVIRONMENT.LIMIT`, and `ENVIRONMENT.ERROR`. Parsing is limited to 512,000 characters, 10,000 lines and 2,000 characters per line per file, YAML depth 20 and 16 aliases, and 4,096 retained scan entries per file (20,000 across the project). Findings are limited to 40 per file and 200 across the module, including limit notices. The response does not include raw values, defaults, error messages embedded in expressions, parser exception text, or raw `env_file` targets.

**Static Ignore File Rules (`IGNORE`):**

| Rule ID | Check | Status logic |
|---|---|---|
| `IGNORE-001` | Git ignore policy | Parsed root and nested `.gitignore` policies pass the availability and syntax check. A missing root policy or unusable uploaded policy is `NOT_CHECKED`. |
| `IGNORE-002` | Docker ignore policy | Select the uploaded `<Dockerfile>.dockerignore` before the context-root `.dockerignore`; a usable selection passes. A missing policy, unusable selection, or unresolved context is `NOT_CHECKED`. |
| `IGNORE-003` | Sensitive path protection | Warn when representative sensitive paths remain included. An uploaded sensitive candidate included in an analyzed Docker context fails. Example, sample, and template suffixes are not treated as sensitive by filename alone. |
| `IGNORE-004` | Dependencies and build output | Warn when evaluated dependency or output paths remain included. Applicable paths come from uploaded artifacts and manifest-specific probes. |
| `IGNORE-005` | Local and repository clutter | Warn when evaluated logs, PID files, temporary/editor files, or Docker `.git` content remain included. |
| `IGNORE-006` | Required inputs | Warn when evaluated manifests, source paths, or supported literal Docker `COPY`/`ADD` inputs are excluded. Unknown or missing input evidence stays `NOT_CHECKED`. |

Policies are evaluated case-sensitively. Supported syntax includes blank lines, comments, escapes, `*`, `?`, bracket sets/ranges, segment `**`, and ordered `!` negation. Git basename patterns apply throughout their directory scope, slash patterns are anchored, directory-only rules affect descendants, and excluded parents are pruned before child policies are considered. Docker patterns are rooted in the build context and are checked against the path and its parents; leading and trailing slashes are cleaned. Named POSIX classes, embedded Docker `**` forms, and malformed patterns are reported as unsupported; the analyzer does not use a partial policy.

Compose build paths must be literal, local, relative, and resolvable against normalized uploaded paths, including a supplied Dockerfile. An unambiguous conventional root `Dockerfile` may use the documented root-context assumption when there are no Compose build hints. Compose overrides are not merged. `DOCKER-006` remains a presence check; it does not evaluate the selected policy.

Each policy is limited to 100,000 characters, 3,000 lines, 512 characters per line, and 1,000 patterns. Project budgets cap retained patterns at 4,000, Compose build descriptors at 64, matching work at 4,000,000 units, and findings at 240. `IGNORE.NOT_CHECKED`, `IGNORE.PARSE_ERROR`, and `IGNORE.LIMIT` make incomplete coverage explicit. Unreadable files remain `UNSUPPORTED`; malformed or over-limit ignore files report `PARSE_ERROR` in the inventory. Findings expose normalized uploaded filenames as existing metadata, line numbers when available, and category-only evidence. They do not include policy text, matched values, raw Compose paths, or exception details.

**Static Spring Boot Configuration Rules (`SPRING_CONFIG`):**

| Rule ID | Check | Status logic |
|---|---|---|
| `SPRING-001` | Production configuration coverage | A usable supplied production candidate passes the coverage check. Missing, conflicted, unsupported, or unresolved production evidence is `NOT_CHECKED`. This does not determine the runtime profile. |
| `SPRING-002` | Management web exposure | Warn on configured wildcard exposure or included sensitive endpoints after supported exclusions and disable settings. `exclude=*`, management port `-1`, or maximum permitted access `none` can establish explicit disablement. Named endpoints respect supported legacy enablement and current access settings; conflicts are `NOT_CHECKED`. |
| `SPRING-003` | Development console | Warn if the supplied production settings explicitly enable the H2 console. |
| `SPRING-004` | Error disclosure | Warn on configured stack traces, error messages, binding errors, or exception details. Support legacy `server.error.*` and current `spring.web.error.*` settings; conflicting aliases are `NOT_CHECKED`. |
| `SPRING-005` | Verbose production logging | Warn on explicit `debug` or `trace`, DEBUG/TRACE root logging, or SQL statement logging. |
| `SPRING-006` | Database schema mutation | Hibernate `create` and `create-drop` fail, `update` warns, and `none` and `validate` pass. Conflicts with supplied native Hibernate settings are `NOT_CHECKED`. |
| `SPRING-007` | Session cookie protection | Warn when HttpOnly or Secure is explicitly disabled for servlet session cookies. Actual cookies and HTTPS depend on deployment. |

Supported input is UTF-8 `application.properties`, `application.yml`/`.yaml`, and the corresponding `application-<profile>` filenames. `prod` and `production` are recognized from filenames, supported single literal document selectors (`spring.config.activate.on-profile` or `spring.profiles`), or a single literal base `spring.profiles.active`. Files are grouped by their parent upload directory, with `src/test/` excluded. Later applicable documents in each file override earlier ones; the supported profile-file overlay takes precedence over base files. Conflicting competing values within the same precedence rank are not selected arbitrarily. These are static production candidates, not a reconstruction of Spring Boot's complete configuration loading order.

The parser supports properties continuations and escapes, conventional multi-document properties separators, and YAML documents with scalar or scalar-list settings. YAML alias references, custom tags, duplicate mapping keys, and malformed input are rejected. Indexed property lists, complex profile selectors, runtime placeholders (including defaults), and conflicting values cannot establish a passing check. Relevant imports or unsupported loading directives invalidate affected effective decisions; their targets are not read. Rules assess explicit settings and do not claim runtime access, TLS state, or framework defaults.

Limits include 200,000 characters and 5,000 lines per file, 2,000 characters per physical line, 4,096 characters per logical value or properties line, 240 characters per key, 16 documents and 1,500 settings per file, YAML depth 20 and 8,000 nodes, 128 list entries, 128 documents and 6,000 settings per project, and 240 findings. `SPRING_CONFIG.NOT_CHECKED`, `SPRING_CONFIG.PARSE_ERROR`, and `SPRING_CONFIG.LIMIT` report missing, rejected, or bounded input. Findings use normalized filenames, available line numbers and category-only evidence. Raw values, fallback text, import targets, and parser exception messages are never returned by this analyzer.

**Task 3.1 Traceability:**

| Requirement | Implementation method | Primary test | Demonstration fixture | Remaining limitation |
|---|---|---|---|---|
| `COMPOSE-001` structure validation | Parsed `services` mapping check | `missingServicesFailsInsteadOfPassing` | Both fixtures | Override files are not merged. |
| `COMPOSE-002` image version policy | Static image/tag/digest classification | `imageTagsDistinguishDefaultLatestExplicitLatestDigestAndBuilds` | Fixture B `db`, Fixture A | No registry lookup or immutability proof. |
| `COMPOSE-003` privileged containers | Boolean and variable classification | `findingsIncludeRuleMetadataAndSafeEvidence` | Fixture B `api` | Runtime capability behavior is not inspected. |
| `COMPOSE-004` container user | Literal user/group parsing with root variants | `rootUserVariantsProduceFindings` | Fixture B `db`, Fixture A | Image-level `USER` inheritance is not resolved. |
| `COMPOSE-005` Docker socket access | Short/long volume source matching | `dockerSocketMountsInShortAndLongSyntaxAreDetected` | Fixture B `api` | Daemon exploitability is not claimed. |
| `COMPOSE-006` host network isolation | `network_mode`, `pid`, and `ipc` checks | `hostNetworkModeIsContextualWarningAndNamespacesAreSeparate` | Fixture B `api`, `worker` | Actual host namespace permissions are not inspected. |
| `COMPOSE-007` published ports | Short/long binding and database-port classification | `publishedPortsDistinguishBindings` | Fixture B | Public reachability is not inferred without network/firewall evidence. |
| `COMPOSE-008` healthcheck configuration | Healthcheck block and test-form classification | `missingAndDisabledHealthchecksAreDistinguished` | Fixture B `worker` | Runtime success and image inheritance are not verified. |
| `COMPOSE-009` restart policy | Literal policy and YAML boolean normalization | `validRestartPoliciesPassAndAlwaysIsNotInherentlyRejected` | Fixture B `worker` | Platform restart outcomes are not evaluated. |
| `COMPOSE-010` risky volume mounts | Short/long volume, bind, named, read-only, and variable classification | `riskyVolumeMountsDistinguishBindsVolumesAndVariables` | Fixture B `api`, Fixture A `db` | Host paths and mounted contents are not resolved. |

**Task 3.2 Regression Coverage:**

| Correction | Primary test |
|---|---|
| Socket-like variable mounts are `NOT_CHECKED` | `variableSocketLikeMountsAreNotCheckedAndConfirmedSocketsStillFail` |
| Dynamic and explicit port bindings, plus `expose` | `publishedPortsDistinguishBindingsDynamicPortsAndExpose`, `singleTokenDatabasePortIsDynamicPublicationNotContainerOnly`, `malformedPortDeclarationsAreNotChecked` |
| Healthcheck `NONE` lists, unresolved disable, and trivial commands | `missingAndDisabledHealthchecksAreDistinguished`, `triviallySuccessfulHealthcheckCommandsAreWarned` |
| Safe and malformed volume findings | `allSafeVolumeMountsStillEmitPassFinding`, `malformedVolumeDeclarationsAreNotChecked` |
| Environment fallback defaults | `hardcodedAndReferencedCredentialsAreDistinguished` |

**Static Dependency Manifest Rules (`DEPENDENCIES`):**

| Rule ID | Check | Status logic | Severity |
|---|---|---|---|
| `DEP-001` | Manifest or lockfile structure | Readable supported syntax and dependency structure passes. Malformed syntax or structure fails. Binary, unsupported, unreadable, or over-limit input is `NOT_CHECKED`. No supported manifest produces `NOT_CHECKED`. | `HIGH` on `FAIL`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `DEP-002` | npm lockfile availability | A supported adjacent npm lockfile passes. `npm-shrinkwrap.json` takes precedence over `package-lock.json`. A manifest with direct dependencies and no lockfile warns; a lock-only directory, empty manifest, or unreadable lockfile is `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `DEP-003` | npm manifest and lockfile consistency | Matching root identity, direct declarations, supported group membership, and locked versions pass. Root/group/spec drift or an unsatisfied concrete locked version fails. Missing or unusable lock data, workspaces, aliases, nonstandard sources, and unsupported version expressions are `NOT_CHECKED`. Version 1 peer resolution is not assumed. | `HIGH` on `FAIL`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `DEP-004` | npm direct version reproducibility | A consistent lockfile passes, including for supported floating ranges. An inconsistent lockfile or a floating declaration without a lockfile warns. Non-floating declarations without sufficient lock evidence are `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `DEP-005` | Maven `SNAPSHOT` versions | A direct `SNAPSHOT` selector, including a value supplied by local dependency management, warns. Fixed selectors pass. Unresolved versions are `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `DEP-006` | Maven dynamic versions | Wildcards, ranges, `LATEST`, `RELEASE`, and `.+` selectors warn. Fixed selectors pass. Unresolved versions are `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `DEP-007` | Maven version availability | Explicit versions and versions resolved from local same-POM management pass. A missing version with no local or external management hint fails. A possible parent-POM or imported-BOM version, or an unresolved identity/property, is `NOT_CHECKED`. | `HIGH` on `FAIL`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `DEP-008` | Duplicate dependency declarations | Distinct direct declarations pass. The same npm dependency repeated with an identical spec across supported groups warns; conflicting npm declarations fail. Repeated Maven coordinates warn when identical and fail when version, scope, or optional settings conflict. Unresolved identities or workspace modes are `NOT_CHECKED`. | `HIGH` on `FAIL`, `LOW` on warning or `NOT_CHECKED`, `INFO` otherwise |

Supported Maven inputs are `pom.xml` files with model version `4.0.0`; Maven supports local same-POM property resolution for project coordinates and dependency fields, including explicit dependency management. Parent POMs, imported BOMs, registries, artifacts, installed package graphs, and runtime build settings are not resolved, so affected checks remain visible as `NOT_CHECKED` rather than guessed. Npm supports the `dependencies`, `devDependencies`, `optionalDependencies`, and `peerDependencies` groups and lockfile formats 1, 2, and 3. Workspaces, `overrides`, `bundledDependencies`, `bundleDependencies`, linked/aliased lock entries, and lockfile version 4 or unknown formats cannot establish complete results.

Supported npm ranges are compared offline, including exact versions, comparisons, caret, tilde, hyphen, wildcard, `x`/`*`, `||`, prerelease, and build-metadata handling documented by the `NpmVersionSpec` tests. Tags, Git/file/URL sources, and unsupported expressions are `NOT_CHECKED`.

Manifests are scoped by parent upload directory: `package.json` is compared only with its adjacent npm lockfile; POM analysis uses declarations and local management in the same POM. Supporting findings use `DEPENDENCIES.NOT_CHECKED`, `DEPENDENCIES.PARSE_ERROR`, and `DEPENDENCIES.LIMIT` for unreadable, malformed, or bounded input. Malformed input also produces `DEP-001=FAIL`; a duplicate dependency-map key produces `DEP-008=FAIL`.

XML parsing disables DOCTYPE declarations, external general and parameter entities, external DTDs, and external schemas. JSON parsing uses document-length, nesting-depth, token-count, name-length, string-length, and number-length constraints. Limits include 512,000 characters per manifest, 32 nesting levels, 40,000 JSON tokens, 12,000 XML elements, 512 declarations per manifest, 2,000 lock entries, and 6,000 retained project entries. Dependency names, declared versions, property values, registry URLs, and raw parser messages are never returned. Findings use normalized file paths, available line numbers, fixed explanations, and `dependency-metadata (values withheld)` evidence.

**Task 8 Traceability:**

| Requirement | Implementation method | Primary test | Demonstration fixture | Remaining limitation |
|---|---|---|---|---|
| `DEP-001` structure | Bounded POM/JSON/lock parsing with explicit invalid, duplicate, unsupported, and limit outcomes | `blocksDoctypesExternalEntitiesAndDeepOrLargeXml`, `malformedManifestStructureFailsWithoutPartialValues` | Risky and regression fixtures | XML/JSON are parsed as data; Maven model inheritance is not reconstructed. |
| `DEP-002` lockfile availability | Adjacent directory-local npm manifest/lock pairing | `npmMissingLockfileWarnsForDependenciesAndDoesNotFlagRangesWhenLockIsConsistent`, `lockOnlyUnsupportedManagersAndBinaryInputsAreReportedAsCoverageGaps` | Risky manifest, corrected pair | No lockfile is generated or downloaded. |
| `DEP-003` consistency | Root identity, direct group, spec, and locked-version comparison | `npmLockfileDriftAndLockedVersionMismatchFailConsistency` | `inconsistent/` regression | Install-time peer and platform resolution is not modeled. |
| `DEP-004` reproducibility | Offline range satisfaction with consistent-lockfile handling | `npmMissingLockfileWarnsForDependenciesAndDoesNotFlagRangesWhenLockIsConsistent`, `npmRangesPassWhenEverySupportedLockfileFormatPinsThem` | Risky and corrected pairs | Only direct declarations are evaluated. |
| `DEP-005` SNAPSHOT policy | Local management resolution and SNAPSHOT classification | `riskyMavenVersionsAndConflictsAreReportedWithoutReturningValues` | Risky POM, corrected POM | Repository metadata is not queried. |
| `DEP-006` dynamic versions | Wildcard, range, and legacy selector classification | `riskyMavenVersionsAndConflictsAreReportedWithoutReturningValues`, `mavenLocalManagementAndPropertyResolutionAvoidFalseFailures` | Risky POM, corrected POM | No version is resolved or downloaded. |
| `DEP-007` version availability | Explicit/local management lookup with parent/BOM uncertainty | `mavenLocalManagementAndPropertyResolutionAvoidFalseFailures`, `parentBomAndProfileManagedVersionsRemainNotChecked` | Risky POM; `parent/` and `bom/` regression | Parent POMs and imported BOMs are not fetched. |
| `DEP-008` duplicates | npm group and Maven coordinate conflict comparison | `npmDuplicateAndConflictingDeclarationsAreDistinguished`, `riskyMavenVersionsAndConflictsAreReportedWithoutReturningValues` | Risky npm/POM, corrected pairs | Workspace and override resolution are not modeled. |

**Static Health and Reliability Rules (`HEALTH_RELIABILITY`):**

| Rule ID | Check | Status logic | Severity |
|---|---|---|---|
| `HEALTH-001` | Health endpoint exposure | Explicit inclusion of the Actuator `health` endpoint passes unless excluded or disabled. Probe groups are not separate endpoint IDs. Endpoint-specific controls take precedence over defaults; the global access cap and disabled management port still apply. Missing or unresolved exposure is `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `HEALTH-002` | Readiness and liveness probes | Explicit probe enablement or two nonempty explicit groups pass. Explicit disablement or an empty group warns. Missing, partial, malformed, or unresolved settings are `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `HEALTH-003` | Health detail and component disclosure | A global or group `always` warns even when roles are unresolved. Explicit global `never` for both values passes if supplied group overrides are also safe. `when-authorized`, unknown overrides, and incomplete settings are `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `HEALTH-004` | Graceful shutdown | Explicit `graceful` and a positive Spring Boot duration of at most seven days pass. Immediate shutdown or an invalid explicit duration warns. A missing or unresolved timeout is `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `RELIABILITY-001` | Compose and Dockerfile healthcheck timing | Analyzable command form and explicit interval and timeout are required for `PASS`. Invalid explicit timing, retries outside 1–1,000, or `timeout >= interval` warn. Startup cadence is independent of the regular interval. Missing or unresolved timing, retries-only declarations, and unusable commands are `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `RELIABILITY-002` | Health-based Compose dependencies | A `service_healthy` dependency passes for a target with a usable explicit test declaration, including literal string commands. Missing or disabled target tests warn. Non-health conditions, absent targets, and unresolved or malformed forms are `NOT_CHECKED`. Interpolated target identifiers are withheld. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |
| `RELIABILITY-003` | Compose container resource constraints | At least one explicit valid limit is required. CPU limits must be positive and at most 1,024, memory must resolve to positive signed 64-bit whole bytes, and PIDs must be integers from 1 to 1,000,000. Missing, invalid, or conflicting limits warn; malformed structures and unresolved quantities are `NOT_CHECKED`. | `MEDIUM` on `WARNING`, `LOW` on `NOT_CHECKED`, `INFO` otherwise |

Spring checks and `SPRING_CONFIG` use the same resolver. Within each directory `prod` and `production` are evaluated independently; later applicable documents override earlier ones in the same file, the matching profile file takes precedence over base files, and same-rank conflicts are unresolved. Potentially applicable unsupported activation or imports remain unresolved. Compose inputs use the restricted data-only parser; overrides are not merged. Spring shutdown accepts ISO and simple Boot durations (unitless values mean milliseconds); container timing uses explicit units and exact fractional values representable in nanoseconds, with an inclusive seven-day cap. Findings use fixed explanations and category-only evidence; raw settings, commands, interpolated identifiers and parser details are withheld.

`HEALTH_RELIABILITY.PARSE_ERROR`, `HEALTH_RELIABILITY.LIMIT`, and format-specific `NOT_CHECKED` findings identify incomplete coverage. Spring budgets include 200,000 characters, 5,000 lines, 16 documents, and 1,500 settings per file, and 128 documents and 6,000 settings per project. Compose reliability uses the existing 200,000-character, depth-20, alias-16 parser with limits of 100 services and 100 dependencies per service. Dockerfiles retain their 100,000-character cap; the selected `HEALTHCHECK` declaration has separate 4,096-character and 128-token caps. At most 240 module findings are returned. Budget-limited and skipped files are not credited as analyzed by this module; merged inventory can still reflect work by other modules. Runtime health, image inheritance, and platform enforcement are not evaluated.

**Task 9 Traceability:**

| Requirement | Implementation method | Primary test | Demonstration fixture | Remaining limitation |
|---|---|---|---|---|
| `HEALTH-001` exposure | Explicit Actuator include/exclude, enablement, access, and management-port evaluation | `riskyFixtureReportsHealthReliabilityWarningsWithoutClaimingRuntimeHealth`, `correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile` | Risky and corrected Spring fixtures | Framework defaults and runtime access are not reconstructed. |
| `HEALTH-002` probes | Probe enablement, groups, and health indicator controls | `correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile` | Corrected Spring fixture | Platform-specific readiness behavior is not verified. |
| `HEALTH-003` disclosure | Detail and component disclosure controls | `malformedAndSensitiveValuesStayOutOfFindings` | Risky and corrected Spring fixtures | Authorization behavior is not exercised. |
| `HEALTH-004` shutdown | Shutdown mode and bounded lifecycle timeout | `placeholdersAndFrameworkDefaultsRemainUnresolved`, `gracefulShutdownUsesExactBoundedDurations` | Risky and corrected Spring fixtures | Shutdown duration is not measured at runtime. |
| `RELIABILITY-001` timing | Compose and Dockerfile option parsing and consistency checks | `containerHealthchecksCompareDurationsAtNanosecondPrecision` | Risky and corrected container fixtures | Healthcheck execution results are not observed. |
| `RELIABILITY-002` dependencies | Compose `service_healthy` target state matching | `riskyFixtureReportsHealthReliabilityWarningsWithoutClaimingRuntimeHealth` | Risky and corrected Compose fixtures | External target services cannot be resolved. |
| `RELIABILITY-003` limits | CPU, memory, and PID limit validation | `correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile` | Risky and corrected Compose fixtures | Limits are not enforced or consumed at runtime. |

### CI/CD pipeline analysis (`CI_CD`)

Upload `.github/workflows/<name>.yml` or `.yaml`, or `.gitlab-ci.yml` at the root of an uploaded repository path. These files are classified as `CI_CONFIG`. Jenkins, Azure Pipelines, unsupported encodings, missing files, unchecked templates, and external includes produce explicit coverage findings. A parse rejection is reflected in inventory; limits leave the module incomplete. No workflow, expression, command, or action is executed or fetched.

| Rule | Supported static decision |
|---|---|
| `CICD-001` | Requires recognizable literal build and test commands, not just job names. Supports common Maven, Gradle, npm/pnpm/yarn, Docker build, and pytest forms. |
| `CICD-002` | GitHub workflow/job token scope: `write-all` or at least three explicitly writable scopes warns. Inferred or external permissions remain unchecked. |
| `CICD-003` | GitHub remote `uses` should pin a full commit SHA or an image digest. Local and dynamic references are unresolved; pinned reusable workflows are not inspected. |
| `CICD-004` | Flags GitHub `pull_request_target` and `workflow_run` for review; GitLab protected variables and merge request trust are external. |
| `CICD-005` | Reuses the bounded static credential detector. Values and sensitive expressions are withheld. |
| `CICD-006` | Flags direct supported untrusted GitHub contexts in script interpolation and GitLab merge request variables used with recognized interpreter forms. Does not analyze shell execution. |
| `CICD-007` | Looks for explicit bounded GitHub job minutes (1–360) or a supported literal GitLab job/default duration. |
| `CICD-008` | Deployment validation checks earlier commands in the same job and explicit, acyclic `needs` links to identifiable validation. Stage scheduling, arbitrary scripts, and dynamic conditions are not inferred. |
| `CICD-009` | Recognizes a named environment with a workflow-dispatch-only GitHub trigger or a GitLab manual job. This does not verify branch protection, repository settings, or approvals. |

Limits: 16 files, 100,000 characters per file and 400,000 per project, one YAML document, nesting 16, aliases disabled, 4,000 YAML nodes, 40 jobs per file, 60 steps per job, and 180 findings. `CICD.INPUT`, `CICD.PARSE_ERROR`, and `CICD.LIMIT` signal incomplete analysis. Rules report one decisive example per file and use fixed explanations and masked evidence.

### Dependency advisory lookup (`VULNERABILITIES`)

Network lookup is **disabled by default**. An operator may set `SHIPSHAPE_ADVISORIES_ENABLED=true` and `SHIPSHAPE_ADVISORIES_PUBLIC_PACKAGES` to a comma-separated list of **explicitly approved public identities**, for example `npm:react,Maven:org.springframework:spring-core`. Enable this only after deployment users are informed that the allowlisted public identities and exact versions will be sent to OSV. Uploads cannot change this configuration or supply destinations. The service sends only the matching ecosystem, package identity and version to `https://api.osv.dev/v1/querybatch`; it does not send filenames, private identifiers, credentials, manifest contents, or scripts.

The module uses the bounded manifest parsers and supports literal numeric Maven release versions on direct JAR declarations and exact three-component npm releases. Ranges, SNAPSHOTs, version properties, aliases, lockfile and transitive selections, versions with qualifiers, and non-allowlisted declarations remain outside coverage. No dependency is installed or resolved against a repository. One batch per project permits at most 32 package/version pairs, with one global in-flight request, an 800 ms transport budget, a 256 kB response limit, no redirects, and no retries. After a rate-limit response, lookups pause for 30 seconds. DNS answers must be public and the connection pins the vetted address while verifying the TLS hostname. The existing analyzer deadline remains authoritative for the request.

`VULN-001` warns on an OSV match and includes optional `advisory` provenance: `id`, `ecosystem`, `packageName`, `version`, `scope` (`DIRECT_DECLARATION`), and `sourceUrl`. `VULN-002` records no returned matches for a successfully checked declaration, at query time. The OSV batch endpoint provides identifiers, not severity scores or fixed versions; the application does not infer either. Unavailable, malformed, over-limit or paginated results report incomplete coverage. An empty reply does not establish that a project or any installed dependency is safe.

**Response Fields:**

| Field | Type | Description |
|---|---|---|
| `source` | string | `MULTIPART_FILES` for selected files or `ZIP_ARCHIVE` for ZIP intake. |
| `projectName` | string | The submitted or default project name. |
| `overallStatus` | string | Aggregate status using the precedence defined in Section 3. |
| `coverageComplete` | boolean | `true` only when every declared module was implemented and no module contains an `ERROR` or `NOT_CHECKED` finding or a file marked `PARSE_ERROR`. |
| `implementedModules` | array | Module names with a registered analyzer in the current pipeline. |
| `incompleteModules` | array | Module names containing at least one `ERROR` or `NOT_CHECKED` finding, or at least one file marked `PARSE_ERROR`. |
| `notCheckedModules` | array | Module names whose aggregate status is `NOT_CHECKED`. |
| `findings` | array | Standardized findings from analyzers and input classification. |
| `modules` | array | Module name, aggregate status, and finding count for each declared module. |
| `inventory` | array | Path, type, size, text status, analyzed flag, and `analysisStatus` (`ANALYZED`, `PARSE_ERROR`, `UNSUPPORTED`, or `NOT_ANALYZED`) for each uploaded file. |
| `limitations` | array | Explicit statements about current coverage and unsupported input. |

**Example Response:**

```json
{
  "source": "MULTIPART_FILES",
  "projectName": "demo",
  "overallStatus": "WARNING",
  "coverageComplete": false,
  "implementedModules": ["DOCKERFILE", "COMPOSE", "SECRETS", "ENVIRONMENT", "IGNORE", "SPRING_CONFIG", "DEPENDENCIES", "HEALTH_RELIABILITY", "CI_CD", "VULNERABILITIES"],
  "incompleteModules": ["COMPOSE", "ENVIRONMENT", "IGNORE", "SPRING_CONFIG", "HEALTH_RELIABILITY", "CI_CD", "VULNERABILITIES"],
  "notCheckedModules": ["COMPOSE", "ENVIRONMENT", "IGNORE", "SPRING_CONFIG", "HEALTH_RELIABILITY", "CI_CD", "VULNERABILITIES"],
  "findings": [
    {
      "ruleId": "DOCKER-001",
      "category": "DOCKERFILE",
      "name": "FROM Instruction",
      "status": "PASS",
      "severity": "INFO",
      "explanation": "A FROM instruction with a readable base reference was found.",
      "suggestedAction": "No action required for this structural rule.",
      "recommendation": "No action required for this structural rule.",
      "filePath": "Dockerfile",
      "lineNumber": 1,
      "maskedEvidence": "FROM [line 1]",
      "limitations": ["Dockerfile instructions are parsed as text; no image build, container execution, shell command, or network lookup is performed."]
    },
    {
      "ruleId": "COMPOSE.NOT_CHECKED",
      "category": "COMPOSE",
      "name": "Compose Analysis",
      "status": "NOT_CHECKED",
      "severity": "LOW",
      "explanation": "No recognized Compose file was found in the uploaded project files.",
      "suggestedAction": "Upload a compose.yaml, compose.yml, docker-compose.yaml, or docker-compose.yml file.",
      "recommendation": "Upload a compose.yaml, compose.yml, docker-compose.yaml, or docker-compose.yml file.",
      "filePath": null,
      "lineNumber": null,
      "maskedEvidence": null,
      "limitations": ["Compose files are analyzed as YAML data and are never executed with Docker Compose."]
    }
  ],
  "modules": [
    {
      "module": "DOCKERFILE",
      "status": "WARNING",
      "findingCount": 8
    },
    {
      "module": "COMPOSE",
      "status": "NOT_CHECKED",
      "findingCount": 1
    },
    {
      "module": "DEPENDENCIES",
      "status": "PASS",
      "findingCount": 6
    }
  ],
  "inventory": [
    {
      "path": "Dockerfile",
      "type": "DOCKERFILE",
      "sizeBytes": 20,
      "textContent": true,
      "analyzed": true,
      "analysisStatus": "ANALYZED"
    },
    {
      "path": "package.json",
      "type": "PACKAGE_MANIFEST",
      "sizeBytes": 90,
      "textContent": true,
      "analyzed": true,
      "analysisStatus": "ANALYZED"
    },
    {
      "path": "package-lock.json",
      "type": "PACKAGE_MANIFEST",
      "sizeBytes": 420,
      "textContent": true,
      "analyzed": true,
      "analysisStatus": "ANALYZED"
    }
  ],
  "limitations": [
    "Servlet multipart may spool uploaded parts to temporary storage; the application reads bytes only for the request and does not persist uploaded files.",
    "Dockerfile, Docker Compose, static secret text, environment configuration, ignore-file, Spring Boot configuration, dependency manifest, and health/reliability rules are implemented in the shared project pipeline.",
    "Health and reliability checks evaluate supplied static configuration only; runtime health, container enforcement, and platform behavior are not verified.",
    "Static secret detection does not validate credentials, resolve references, or prove production readiness.",
    "Static environment analysis does not resolve runtime values or prove that a deployment is production-ready.",
    "Ignore analysis evaluates uploaded policies and paths only, not Git tracking state or actual Docker build contents.",
    "Spring Boot checks evaluate supplied production candidates only; no external configuration or runtime profile is resolved.",
    "Dependency checks evaluate uploaded direct declarations and supported lock metadata; parent POMs, external BOMs, registries, installed packages, and unsupported workspace modes are not resolved.",
    "ZIP input reads supported files within archive limits; remote repository intake is not supported.",
    "Uploaded files are not executed or built. Opt-in advisory queries send only approved public package identities and exact versions."
  ]
}
```

The abbreviated example shows field shape only and is not an observed response; a real response includes all declared modules and their findings.

HTTP 200 means the request was processed. `overallStatus` and `coverageComplete` describe static checks on the supplied files; neither establishes runtime health or production readiness.

**Status Codes:**

- `200 OK`: The uploaded project was accepted. Review module statuses and `coverageComplete` for partial analysis, timeouts, and analyzer failures.
- `400 Bad Request`: No files were supplied, a limit was exceeded, a path was unsafe, a file was unreadable, or the request was malformed.
- `503 Service Unavailable`: Multipart admission is full. Reject before parsing; release an admitted slot only after both MVC cleanup and the termination of any workers from that upload.

**Security Requirement:** The application reads uploaded bytes only for the request and does not persist uploaded files. The servlet container may spool multipart parts to temporary storage before application code reads them, so the API does not claim that upload handling is exclusively memory-based. The backend does not write project files to its own storage, execute them, build images, invoke Git, Docker Compose or other container runtimes, or send them to external services. Compose and Spring YAML are parsed as data with restricted tags and parser limits. Dependency XML disables DOCTYPE declarations, external entities, and external DTD/schema access; dependency JSON uses bounded stream constraints. The environment, ignore, Spring Boot, and dependency analyzers do not read host environment variables or follow uploaded paths onto the host filesystem. The Spring Boot analyzer does not invoke Spring's runtime loaders; the dependency analyzer does not invoke Maven, npm, Git, registries, or package managers. Health and reliability analysis parses supplied settings only and never executes healthcheck commands, probes runtime endpoints, or enforces container limits. Secret detection is static and bounded, never authenticates with detected values, and never returns raw or partially exposed credentials.

## 3. Result Statuses

The implemented APIs use the following uppercase status values:

- **PASS:** The check passed.
- **WARNING:** A potential issue or improvement opportunity was identified.
- **FAIL:** The check failed or a significant issue was detected.
- **NOT_CHECKED:** A rule exists conceptually but was not run.
- **NOT_APPLICABLE:** The rule was not relevant to the submitted input.
- **ERROR:** Input could not be analyzed safely or correctly.

Each finding includes a check name, a status, a rule-specific severity, and an explanatory message. A suggested action and recommendation are included when applicable. Severity is independent from status; an unresolved rule can be `NOT_CHECKED` with `LOW` severity, and a structural failure can be `FAIL` with `HIGH` severity. The website endpoint continues to return only `PASS`, `WARNING`, and `FAIL`; the standalone Dockerfile endpoint can also return `NOT_CHECKED`.

The `overallStatus` is computed from the findings in this precedence order:

1. `ERROR` if any finding has status `ERROR`.
2. `FAIL` if there are no `ERROR` findings but at least one `FAIL`.
3. `WARNING` if there are no `ERROR` or `FAIL` findings but at least one `WARNING`.
4. `NOT_CHECKED` if there are no higher-priority findings but at least one rule was not checked or input could not be evaluated.
5. `PASS` if every evaluated rule passed and there are no `NOT_CHECKED` findings.
6. `NOT_APPLICABLE` if no actionable finding exists and all findings are not applicable.

An empty finding set also produces `NOT_CHECKED`. An overall `PASS` therefore does not hide incomplete analysis coverage.

## 4. Error Handling

The implemented API returns JSON error responses in the following form:

```json
{
  "error": "Host not allowed"
}
```

Validation errors, blocked destinations, timeouts, and request failures return HTTP `400 Bad Request`. Unexpected exceptions are also returned as HTTP `400` with the generic message `Request failed`.

Current error messages include:

| Situation | Example Error Message |
|---|---|
| Missing or blank URL | `URL is required` |
| Malformed URL | `Malformed URL` |
| Missing or invalid host in URL | `Invalid host` |
| Missing or unsupported scheme | `Unsupported scheme` |
| Credentials in URL | `Credentials not allowed in URL` |
| Blocked host or resolved address | `Host not allowed` |
| Request timeout | `Request timed out` |
| Network or request failure | `Request failed` |
| Redirect loop | `Redirect loop detected` |
| More than five redirects | `Too many redirects` |
| Invalid redirect location | `Invalid redirect location` |
| Missing or blank Dockerfile content | `Dockerfile content is required` |
| Dockerfile content over 100,000 characters | `Dockerfile content is too large` |
| No uploaded files | `At least one file is required` |
| More than 200 uploaded files | `Too many uploaded files` |
| Duplicate uploaded file path | `Duplicate uploaded file path` |
| Unsafe uploaded file path | `Unsafe file path` |
| Uploaded file over 512,000 bytes | `Uploaded file is too large` |
| Uploaded files over 5,000,000 bytes in total | `Uploaded files are too large in total` |

Example request for a blocked destination:

```json
{
  "url": "http://127.0.0.1/"
}
```

Example response:

```json
{
  "error": "Host not allowed"
}
```

The error handler avoids exposing internal implementation details. Expected errors do not crash the backend. Dockerfile validation errors use the same JSON error shape.

## 5. Security Considerations

- Validate URLs before sending requests.
- Revalidate redirect destinations.
- Block localhost, private IP addresses, and internal network destinations.
- Apply connection and request timeouts.
- Analyze Dockerfile content as text and never execute it.
- Limit Dockerfile content to 100,000 characters.
- Limit multipart uploads by file count, per-file size, total size, path length, and project name length.
- With `file-size-threshold=0B`, the servlet container can spool nonempty multipart parts to temporary disk storage immediately. The server needs writable temporary storage.
- Normalize and validate uploaded paths before use; reject absolute paths, drive-letter paths, traversal segments, and control characters.
- Read uploaded bytes only for the request. The application does not persist project files.
- Return evidence only as `KEYWORD [line N]`; never return instruction arguments, URLs, credentials, environment values, JSON secrets, or shell command text.
- Do not invoke Docker, containers, shell commands, external services, or AI services for Dockerfile analysis.
- Parse dependency XML without DOCTYPE, external entities, or external DTD/schema access, and parse dependency JSON with bounded stream constraints.
- Do not invoke Maven, npm, package managers, registries, or dependency installation for dependency analysis; withhold dependency names, versions, properties, and registry URLs from findings.
- Avoid exposing internal implementation details in error messages.
- Each website connection uses its pinned numeric address without DNS fallback or proxy routing. The service validates each followed redirect as a separate hop. Deployment-level egress restrictions are outside the application's verification.

## 6. Scope and Limitations

The implemented API supports the health check, the website readiness check, rule-based Dockerfile static analysis, and shared multipart project analysis with Dockerfile, Compose, secret, environment, ignore-file, Spring Boot configuration, dependency manifest, and health/reliability analyzers. Dockerfile analysis does not build an image, run a container, execute instructions, or check registry state. Heredoc bodies are skipped and reported as unresolved syntax rather than analyzed, and arbitrary shell command text is not interpreted. Compose analysis parses each file independently and does not merge overrides or resolve runtime inputs. Ignore analysis uses the supplied policies and build hints; it does not read the Git index or global excludes, resolve dynamic or remote build contexts, or inspect live build contents. Spring Boot analysis does not load imports or infer runtime profiles, defaults, or deployment access. Dependency analysis does not resolve parent POMs, external BOMs, registries, artifacts, installed dependency graphs, lockfile versions above 3, workspaces, overrides, or bundled dependencies. Health and reliability analysis does not execute healthchecks, verify runtime health, enforce resource limits, or inspect Kubernetes, external monitoring, or platform behavior. Secret detection does not validate credentials, resolve references, parse every structured format, or prove production readiness. The API does not provide penetration testing, continuous monitoring, Kubernetes analysis, automatic remediation, or a guarantee of complete security.

The Project Analysis tab validates selected files and their editable relative paths, then builds browser `FormData` with one `files` part per file. The frontend relies on the browser to set the multipart boundary and checks path length and duplicates using the transmitted filename (`"` is represented as `%22`). The result view presents the aggregate status alongside explicit coverage, module summaries, file inventory, findings, remediation, and limitations. It renders the six statuses distinctly and does not display source content, raw credential values, or arbitrary upload error bodies. Website and standalone Dockerfile requests continue to use JSON.

## 7. Implementation Status

**Implemented:**

- `GET /api/health`
- `POST /api/checks/website`
- `POST /api/checks/dockerfile`
- `POST /api/projects/analyze/files`
- Shared `ProjectContext`, standardized `Finding`, `FindingStatus`, `FindingSeverity`, and `ProjectAnalyzer` pipeline
- Explicit aggregate status precedence with `PASS`, `WARNING`, `FAIL`, `NOT_CHECKED`, `NOT_APPLICABLE`, and `ERROR`
- Rule-specific severity values `INFO`, `LOW`, `MEDIUM`, and `HIGH`
- Multipart input limits, explicit Spring multipart configuration, path validation, and file classification
- Analyzer failure isolation with non-sensitive `ERROR` findings
- Explicit coverage reporting through `coverageComplete`, `implementedModules`, `incompleteModules`, and `notCheckedModules`
- URL validation and SSRF protection
- Redirect target revalidation
- Reachability and HTTP status reporting
- Response-time measurement
- HTTPS detection
- Security-header inspection
- Static Dockerfile parsing with comments, continuations, CRLF input, case-insensitive instructions, and final-stage-chain inheritance
- Eight Dockerfile rules plus optional unsupported-syntax reporting, with variable-aware `FROM`/`USER`, heredoc body skipping, COPY/ADD operand parsing, zero-padded root detection, bare `HEALTHCHECK CMD` warnings, and segment-aware broad-permission detection
- Explicit project Dockerfile input findings: `DOCKERFILE.EMPTY` as `FAIL`, `DOCKERFILE.LIMIT` as `NOT_CHECKED`, and `DOCKERFILE.ERROR` for unexpected failures, each marking the file `PARSE_ERROR` and the module incomplete
- Restricted SnakeYAML parsing with safe tags, duplicate-key rejection, alias limits, nesting-depth limits, and document-size limits
- Ten production-readiness Compose rules: structure, image version policy, privileged containers, container user, Docker socket access, host network isolation, published ports, healthcheck configuration, restart policy, and risky volume mounts, with supporting parser, image/build, and narrow environment-secret findings
- Eight static secret-detection rules: password/secret assignments, AWS credentials, API keys/tokens, GitHub tokens, PEM private keys, URL credentials, environment fallbacks, and Dockerfile literal assignments
- Eight static environment configuration rules and six bounded Git/Docker ignore rules
- Seven static Spring Boot production configuration rules with file and line provenance
- Eight static dependency manifest rules with directory-scoped Maven/npm analysis and offline lockfile comparison
- Seven static health and reliability rules across Spring Boot, Compose, and Dockerfile inputs
- Secret-safe evidence that never includes instruction arguments, environment values, or detected credential values

The website-check, Dockerfile-analysis, and project-analysis endpoints are implemented in the backend and covered by automated backend tests.

**Planned, not implemented:**

- A versioned `/api/v1` endpoint
- Remote repository input
- `.dockerignore` rule parsing and registry/signature verification
- Broader end-to-end automated testing

### ZIP project intake

`POST /api/projects/analyze/zip` accepts `multipart/form-data` with one `archive` ZIP part and optional `projectName`. It returns the same inventory, coverage and findings contract as file intake. The same multipart admission gate covers decoding and analyzer execution. ZIP data is read in request memory; no entries are extracted or executed.

Limits are 1,000,000 compressed bytes, 240 entries including directories, 200 files, 512,000 bytes per file, 5,000,000 total expanded bytes and a 100:1 per-entry ratio. Supported entries are stored or deflated regular files with safe UTF-8 project-relative paths. Unsafe names, duplicate normalized paths, path conflicts, symbolic links, special files, recognized nested archives and corrupt input return HTTP 400. Binary entries are marked `UNSUPPORTED`. Directory paths are preserved for files and directory entries are not analyzed. Remote repository fetching is deferred.
AWS deployment and other future work are outside the scope of this API document and remain planned.
