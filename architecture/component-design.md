# ShipShape – Component Design

## 1. Overview

ShipShape is a Pre-Deployment Readiness Checker that evaluates a website URL and analyzes Dockerfile, Docker Compose, and supported project text with predefined static rules, including secret detection, environment configuration, ignore files, Spring Boot production configuration, dependency manifests, and health/reliability settings. The system consists of a React and TypeScript frontend and a Java Spring Boot backend.

The current implementation reports results with `PASS`, `WARNING`, `FAIL`, `NOT_CHECKED`, `NOT_APPLICABLE`, and `ERROR` statuses. Rule-specific severities are `INFO`, `LOW`, `MEDIUM`, and `HIGH`. Explanations, recommendations, evidence, limitations, and explicit coverage metadata are returned where applicable.

## 2. System Components

### 2.1 Frontend

**Technology:** React and TypeScript

The frontend provides Website Check, Dockerfile Analysis, and Project Analysis tabs. Project Analysis validates file sizes and normalized, editable relative paths before appending each file to `FormData` with the relative filename. The existing `/api` development proxy forwards the multipart request. The results show the overall status separately from coverage, with module summaries, the file inventory, findings, suggested actions, and limitations.

### 2.2 Backend REST API

**Technology:** Java and Spring Boot

The backend receives requests from the frontend and coordinates the analysis process. It routes website-check requests to the URL Safety Validator and Website Readiness Checker, standalone Dockerfile requests to the Dockerfile Rule Analyzer, and multipart project requests to the shared project analysis pipeline, including the dependency manifest analyzer.

It also handles validation errors, status aggregation, and response formatting.

### 2.3 URL Safety Validator

This component validates submitted URLs before the system sends requests to target websites.

`UrlValidator` checks HTTP(S) URL syntax, hostname restrictions, and resolved addresses. `WebsiteCheckService` resolves once per hop and rejects the entire result if any address is blocked. Each followed redirect goes through the same policy.

`PinnedWebsiteHttpTransport` opens a direct socket to the approved numeric address using Apache HttpClient. The requested hostname remains the HTTP and TLS identity, including certificate hostname verification and SNI. The transport has no DNS fallback, automatic redirects, or socket reuse across hops.

### 2.4 Website Readiness Checker

This component performs the website checks defined in the project requirements:

- Website reachability and HTTP status code
- Response time measurement
- HTTPS usage
- Selected HTTP security header checks

The component returns the findings to the backend for result formatting.

### 2.5 Project Input Service

This component accepts multipart file arrays, validates the project name and relative paths, enforces file count and size limits, decodes text as strict UTF-8, and classifies each file into a project file type.

Binary files, files containing NUL bytes, and invalid UTF-8 content are classified as `UNSUPPORTED` and are not analyzed. Uploaded bytes are read only for the request and are not persisted by the application. The servlet container may spool multipart parts to temporary storage.

### 2.6 Shared Project Analysis Pipeline

The shared pipeline builds a request-scoped `ProjectContext` and identifies modules by their registered Spring bean names. A bounded executor runs each module's analysis and inventory callback under one monotonic module budget, capped by the remaining project budget. Results are merged in declared module order; failures are sanitized `ERROR` findings, and modules that cannot finish are `NOT_CHECKED`. Inventory entries distinguish `ANALYZED`, `PARSE_ERROR`, `UNSUPPORTED`, and `NOT_ANALYZED`; a parse failure takes precedence, and an unfinished job contributes no inventory entries. An admission lease retains the upload slot until MVC cleanup and all accepted workers finish, even if Java interruption cannot stop a timed-out analyzer immediately.

The response includes per-module summaries, a `coverageComplete` flag, `implementedModules`, `incompleteModules`, a `notCheckedModules` list, the file inventory, limitations, and standardized findings. An overall `PASS` is impossible when any module contains an `ERROR` or `NOT_CHECKED` finding. A file marked `PARSE_ERROR` also makes its module incomplete, even when the module produced no unresolved finding.

### 2.7 Dockerfile Rule Analyzer

This component analyzes an uploaded Dockerfile as text and checks it against eight static rules:

1. `DOCKER-001`: readable `FROM` instruction.
2. `DOCKER-002`: base image version or digest handling.
3. `DOCKER-003`: non-root user in the final-stage chain.
4. `DOCKER-004`: explicit working directory in the final-stage chain.
5. `DOCKER-005`: explicit startup command in the final-stage chain.
6. `DOCKER-006`: `COPY` and `ADD` usage.
7. `DOCKER-007`: explicit broad permission patterns.
8. `DOCKER-008`: health check declaration form.
9. `DOCKER.SYNTAX`: optional unsupported-syntax finding.

The analyzer follows `FROM <earlier-stage-alias>` references to evaluate inherited configuration. It does not treat unrelated earlier stages as part of the final runtime stage. It parses comments, blank lines, leading whitespace, case-insensitive instruction names, CRLF endings, and backslash continuations, including blank and comment lines inside a continuation. Unescaped `$NAME` and `${NAME}` references remain unresolved; escaped `\$` is literal. `USER root` and all-zero numeric UIDs are treated as root. Broad `COPY` sources are recognized through flags, JSON, shell-quoted, and multiple-source forms, while `--from` copies are excluded. Broad `chmod` and `COPY`/`ADD` `--chmod` patterns are detected segment by segment, including recursive and symbolic forms.

The analyzer skips detected heredocs and reports `DOCKER.SYNTAX` `NOT_CHECKED`. When it cannot delimit a detected heredoc it stops parsing; it does not implement a full shell or Dockerfile grammar. Blank or oversized project Dockerfiles produce `DOCKERFILE.EMPTY` or `DOCKERFILE.LIMIT` and are marked `PARSE_ERROR`; unexpected analyzer failures produce `DOCKERFILE.ERROR`.

Evidence is limited to `KEYWORD [line N]`; instruction arguments, URLs, credentials, environment values, and shell command text are never returned.

### 2.8 Docker Compose Analyzer

This component analyzes uploaded Compose files in the shared project pipeline. It recognizes `compose.yaml`, `compose.yml`, `docker-compose.yaml`, and `docker-compose.yml`, then parses each file as YAML data with a restricted SnakeYAML configuration. It emits per-service findings with a sanitized `serviceIdentifier` and applies ten required production-readiness rules:

1. `COMPOSE-001`: Compose structure validation through a non-empty string-keyed `services` mapping.
2. `COMPOSE-002`: image version policy for explicit tags, digests, untagged images, `latest`, variables, and build-only services.
3. `COMPOSE-003`: privileged container handling with literal booleans and unresolved values distinguished.
4. `COMPOSE-004`: explicit non-root user handling, including root user/group variants and `NOT_CHECKED` inheritance.
5. `COMPOSE-005`: Docker socket access detection in short and long volume syntax, including read-only mounts and socket-like variable paths.
6. `COMPOSE-006`: contextual host network, PID namespace, and IPC namespace isolation findings.
7. `COMPOSE-007`: explicit and dynamic published-port analysis with `expose` separated from `ports`, IPv4/IPv6, malformed declarations, and database/admin port distinctions.
8. `COMPOSE-008`: healthcheck declaration, test-form, disable, scalar or list `NONE`, unresolved disable, malformed, trivial-command, and variable handling.
9. `COMPOSE-009`: restart policy validation and YAML boolean normalization without treating `always` as inherently unsuitable.
10. `COMPOSE-010`: risky volume mount classification for host root, sensitive directories, named, anonymous, read-only, ordinary bind, variable, and malformed mounts, with an explicit pass when all evaluated mounts are safe.

Supporting parser and inventory checks are kept separate: `COMPOSE.SUPPORT.FILE_NAME`, `COMPOSE.SUPPORT.SAFE_YAML`, `COMPOSE.SUPPORT.DOCUMENT_COUNT`, `COMPOSE.SUPPORT.IMAGE_OR_BUILD`, and `COMPOSE.SUPPORT.ENVIRONMENT_SECRETS`. Parser failures use `COMPOSE.PARSE_ERROR`; missing input uses `COMPOSE.NOT_CHECKED`; analyzer failures use `COMPOSE.ERROR`. Unsafe tags, duplicate keys, recursive keys, excessive aliases, excessive nesting, blank content, and oversized content produce `COMPOSE.PARSE_ERROR` without raw parser details. Environment values and fallback literals are never included in explanations or evidence. No Compose command, container runtime, host file, registry, or network lookup is performed.

### 2.9 Static Secret Detector

This component runs as a `ProjectAnalyzer` in the shared project pipeline and scans supported text files with bounded line-based rules. It recognizes `.env` variants, `application.properties`, YAML and JSON configuration, Dockerfile variants, Compose files, GitHub Actions workflows, and common Java, JavaScript, TypeScript, Python, and shell sources. A bounded assignment parser handles quoted keys, multiple assignments on one line, JSON-style objects, legacy Dockerfile `ENV KEY VALUE` syntax, and case-insensitive Dockerfile `ENV`, `ARG`, and `RUN` instructions. Binary, unsupported, and non-text files are reported as unsupported for this module.

The eight primary rules cover password/secret assignments, AWS credentials, API keys and tokens, GitHub personal access tokens, PEM private keys, credentials in connection URLs, sensitive environment fallbacks with literal defaults, and literal sensitive assignments in Dockerfile `ENV`, `ARG`, or `RUN` instructions. Comments, explicit or example-file placeholders, empty values, environment references, secret-store references, runtime lookups, and mixed literal/reference values are treated as non-literal or unresolved values; sensitive references produce `SECRET.REFERENCE_NOT_RESOLVED` as `NOT_CHECKED`. Literal dollar-sign passwords, misleading `test`/`your` prefixes, and multiple literal assignments on one line are reported. Compose deduplication applies only to assignments actually covered by `COMPOSE.SUPPORT.ENVIRONMENT_SECRETS`; raw token, key, private-key, URL-credential, and fallback patterns are still reported.

No detected or partially exposed credential value is returned. Rule evidence is category-only, such as `password-or-secret (value withheld)`. Processing is limited to 512,000 characters per file, 10,000 lines, 2,000 characters per line, and 40 findings per file; limits preserve earlier findings and produce `SECRET.LIMIT` as `NOT_CHECKED` with incomplete coverage. Dockerfile literal-secret remediation recommends BuildKit secret mounts. The detector never authenticates with detected values, contacts credential providers, validates secrets, or claims that a passing scan proves production readiness.

### 2.10 Static Environment Configuration Analyzer

Spring registers `EnvironmentProjectAnalyzer` as the fourth `ProjectAnalyzer`. `EnvironmentConfigurationService` extracts declaration names, empty-value flags, scoped references, and `env_file` metadata from `ProjectContext`. The analyzer emits only standardized `Finding` objects and file results through the existing multipart endpoint. It does not pass the parser's internal records into the API response.

Dotenv parsing detects malformed assignments, unusual names, and duplicates; adjacent example pairs are compared by name. Directory ancestry and exact simple profile hints constrain declaration lookup. Compose service `environment` values are container outputs and do not satisfy interpolation lookups. `env_file` references are normalized relative to the Compose file and checked against uploaded UTF-8 text paths only. A path match does not establish runtime contents, load order, or interpolation scope. Spring YAML is traversed as data, with simple profile activation evaluated per document as a static matching hint.

The module caps input characters, lines, line length, YAML depth and aliases, retained declaration/reference records, and finding counts. Missing input, bounded scans, unsafe YAML and unclassifiable expressions are visible through `NOT_CHECKED`, `incompleteModules`, and relevant inventory entries. Explanations and masked evidence are generated from fixed text; they contain no raw values, fallbacks, explicit error text, source lines, or unresolved `env_file` paths.

### 2.11 Static Ignore File Analyzer

`IgnoreProjectAnalyzer` is the fifth shared `ProjectAnalyzer`. `ProjectInputService` classifies text ignore policies as `IGNORE_CONFIG` before recognizing Dockerfile variants. `IgnoreFileAnalysisService` compares uploaded paths and representative probes against Git and Docker ignore policies, then reports the results through the existing findings and inventory models.

Git walks each candidate's ancestors, applies the deepest applicable policy first when choosing a decision, and stops at an excluded parent. Docker applies ordered matches against the candidate path and its parents within a selected context. The analyzer reuses the restricted Compose parser to obtain literal local context and Dockerfile hints. The Dockerfile-specific policy takes precedence over the context-root policy, including when the specific policy is unusable. The Dockerfile analyzer's `DOCKER-006` continues to check availability only.

`IgnorePatternMatcher` uses bounded iterative matching, without compiling uploaded patterns into backtracking regular expressions. Policy, context, matching-work, and finding limits produce explicit incomplete coverage. Internal patterns, path decisions, and parser details are not serialized; findings include fixed descriptions, normalized uploaded filenames, line numbers when available, and category-only evidence.

### 2.12 Static Spring Boot Configuration Analyzer

`SpringConfigProjectAnalyzer` registers `SPRING_CONFIG` as the sixth shared module and reports results through the existing findings, file inventory, and coverage model. `SpringConfigParser` reads uploaded UTF-8 properties and YAML as bounded data. YAML is composed into nodes and traversed; it does not construct application objects. The parser retains internal key/value shapes and provenance without serializing them.

`SpringConfigurationAnalysisService` groups uploaded files by their parent directory and evaluates supported `prod` and `production` candidates separately. Later matching documents apply within each file, profile-specific files overlay base files, and conflicting values at the same precedence remain unresolved. The service reports seven checks for visible production settings. Missing documents, unsupported loading directives, parser limits, and applicable conflicts are explicit coverage gaps rather than passing settings.

The analyzer does not use Spring's runtime configuration loaders or resolve placeholders or imports. Actuator, development-console, error, logging, schema, and cookie findings report fixed explanations and normalized file/line provenance. Values and parser errors are withheld. This module assesses Spring settings; environment references and credential patterns remain the responsibility of `ENVIRONMENT` and `SECRETS`.

### 2.13 Static Dependency Manifest Analyzer

`DependencyProjectAnalyzer` registers `DEPENDENCIES` as the seventh shared analyzer. It accepts uploaded `pom.xml`, `package.json`, and `package-lock.json` files, groups them by parent directory, and reports through the existing findings, file inventory, and coverage model. `DependencyManifestParser` uses a hardened SAX parser for Maven XML and constrained Jackson streaming for npm JSON; `DependencyAnalysisService` applies the eight static rules; `NpmVersionSpec` performs offline direct-range comparison.

The eight checks cover manifest structure, npm lockfile availability, manifest/lockfile consistency, npm direct-version reproducibility, Maven `SNAPSHOT` versions, Maven dynamic selectors, Maven version availability, and duplicate or conflicting declarations. Maven property resolution is limited to same-POM values. Parent POMs, external BOMs, registries, artifacts, and installed dependency graphs are not resolved; possible external management is reported as `NOT_CHECKED`. npm lockfile versions 1, 2, and 3 are supported for direct comparison. Workspaces, overrides, bundled dependencies, linked or aliased lock entries, unsupported sources, and lockfile version 4 produce explicit coverage gaps instead of guessed results.

The XML parser disables DOCTYPE, external entities, external DTDs, and external schemas. JSON input is bounded by document length, nesting depth, token count, and value length. Additional limits cover declarations, lock entries, project entries, and findings. Dependency names, versions, properties, registry URLs, parser text, and source lines are not serialized. Findings contain fixed explanations, normalized file/line provenance, and category-only evidence. Uploaded manifests are never executed, built, installed, or resolved with Maven, npm, Git, registries, or the network.

### 2.14 Static Health and Reliability Analyzer

`HealthReliabilityProjectAnalyzer` registers `HEALTH_RELIABILITY` in the shared project pipeline. `HealthReliabilityAnalysisService` combines Spring Boot production settings, Compose declarations, and Dockerfile healthcheck options into seven static rules. It reuses the bounded Spring parser and production resolver, the restricted Compose reliability view, and the Dockerfile healthcheck command-form check.

The Spring resolver evaluates `prod` and `production` independently and withholds a conclusion for unresolved settings or potentially applicable unsupported activation. Compose dependency findings distinguish missing or disabled checks from malformed and unresolved checks. Resource quantities are normalized without rounding before bounds and consistency checks. Raw settings, interpolated service identifiers, healthcheck command text and parser details are not serialized.

The isolated worker returns findings and per-file outcomes from the same evaluation. Limits and output truncation preserve incomplete-module reporting without marking skipped work analyzed; the shared inventory still merges other analyzers' outcomes. Existing parser budgets and the 240-finding cap remain in place. The Dockerfile healthcheck budget applies to the selected declaration independently of the file size budget.

Shutdown uses Spring Boot duration syntax and a seven-day bound. Compose and Dockerfile share one timing check using exact nanoseconds for explicitly unit-tagged durations within that bound. A faster startup interval is valid. No command is executed, and no runtime health or resource enforcement is inferred.

### 2.15 Dependency Advisory Lookup

`VulnerabilityProjectAnalyzer` selects bounded direct versions from the existing dependency parsers and checks them against an operator-controlled public allowlist. `OsvAdvisoryClient` sends at most one batch to a fixed OSV endpoint using the shared address-pinned HTTPS transport. One request may be active; the deadline watchdog closes its socket, and the in-flight slot and analyzer lease remain held until blocking work exits. No uploads or private identities are forwarded. Incomplete lookup cannot produce a clean project verdict. Advisory details are optional public provenance; the frontend only links to the expected OSV origin.

### 2.16 Result Formatter

This component combines findings into a consistent result structure.

Each finding includes a stable rule ID, category, name, status, severity, explanation, suggested action, recommendation, file path, line number, masked evidence, service identifier, and limitations. Aggregate status precedence is `ERROR`, `FAIL`, `WARNING`, `NOT_CHECKED`, `PASS`, then `NOT_APPLICABLE`.

## 3. Component Interactions

1. The user submits a website URL, pastes Dockerfile content, or selects project files and edits their relative paths in the frontend.
2. The frontend sends JSON for website and standalone Dockerfile checks or `multipart/form-data` for project analysis.
3. For website checks, the backend uses the URL Safety Validator before initiating website requests.
4. If the URL is accepted, the Website Readiness Checker performs the defined checks.
5. For standalone Dockerfile analysis, the backend sends the submitted text to the Dockerfile Rule Analyzer.
6. For multipart project analysis, the backend validates the files with the Project Input Service and runs eight analyzers: Dockerfile, Compose, secrets, environment, ignore files, Spring Boot configuration, dependencies, and health/reliability.
7. The Result Formatter organizes the findings into a consistent response.
8. The frontend displays the results to the user.

## 4. Error Handling and Security

The backend handles unreachable websites, request timeouts, invalid responses, validation failures, and analyzer exceptions without crashing. Expected errors return structured JSON responses. Internal exception details are not exposed.

The URL Safety Validator blocks requests to localhost, private IP addresses, and internal resources. Redirect destinations are revalidated before further requests are made.

Multipart input is limited by file count, per-file size, total size, path length, and project name length. Paths are normalized and checked for absolute paths, drive letters, traversal segments, empty segments, and control characters.

Dockerfile analysis is limited to static text inspection. Heredoc bodies are not analyzed, and arbitrary shell scripts, including `sh -c 'chmod ...'`, are not interpreted. Compose, Spring YAML, and health/reliability analysis use restricted data-only parsing. Dependency XML disables DOCTYPE, external entities, and external DTD/schema access, and dependency JSON uses bounded stream constraints. Secret detection is limited to bounded pattern inspection and never returns raw or partially exposed credentials. Environment, ignore, Spring Boot configuration, dependency, and health/reliability analysis use only uploaded input; they do not access host environment variables, Git settings, registries, build tools, the host filesystem, or external configuration. Uploaded content is never executed, built, persisted by application code, or sent to external services. Healthchecks are never run.

## 5. Scope and Limitations

ShipShape focuses on basic website readiness checks and bounded static Dockerfile, Compose, secret, environment, ignore-file, Spring Boot configuration, dependency manifest, and health/reliability analysis. It does not perform penetration testing, continuous monitoring, Kubernetes analysis, automatic remediation, registry lookup, image signature verification, Compose override merging, runtime variable resolution, or credential validation. Ignore matching does not reproduce Git tracking state or a live Docker build. Spring Boot configuration analysis models a supported subset of production overlays and does not verify framework defaults, activation at runtime, or network access. Dependency analysis compares uploaded direct declarations and supported lock metadata; it does not resolve parent POMs, external BOMs, registries, artifacts, installed dependency graphs, npm workspaces, overrides, or bundled dependencies. Health and reliability analysis does not execute healthchecks, verify runtime health, enforce resource limits, or inspect Kubernetes, external monitoring, or platform behavior.

Dockerfile, Compose, secret, environment, ignore-file, Spring Boot configuration, dependency manifest, and health/reliability rules are implemented in the shared project pipeline. CI/CD and vulnerability feeds, along with missing applicable inputs, are explicitly reported as `NOT_CHECKED`. Project Dockerfile input errors are reported explicitly and make the Dockerfile module incomplete.

## 6. Implementation Status

The website check, standalone Dockerfile check, and multipart Project Analysis are available in the local browser UI. The isolated pipeline includes [CI/CD analysis](../evidence/task-10/) and [opt-in dependency advisory lookup](../evidence/task-11/). See the [Week 8 diagram guide](../evidence/week-08/architecture-diagram-guide.md) for the original system diagram. ZIP input, GitHub repository intake, and AWS deployment are not implemented.
