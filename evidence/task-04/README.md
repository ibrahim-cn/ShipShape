# Task 4 Evidence: Static Secret and Credential Detection

## Scope

Task 4 adds a real static secret detector to the shared multipart project analysis pipeline. It reuses `ProjectAnalyzer`, `ProjectContext`, standardized `Finding`, module coverage, and `POST /api/projects/analyze/files`; no separate secret API was introduced.

## Verification Environment

- Backend: Java 17 and Spring Boot, run locally from `backend/`.
- Frontend build: Node.js with npm, run locally from `frontend/`.
- Live API base URL: `http://localhost:8080`.

## Automated Verification

Backend test command (with Java 17 configured):

```bash
mvn test
```

Result after Task 4.1: `180` tests run, `0` failures, `0` errors, `0` skipped, `BUILD SUCCESS`. The focused Task 4.1 regression suite recorded `23` tests, `0` failures, `0` errors, `0` skipped, `BUILD SUCCESS`.

Frontend build command:

```bash
npm run build
```

Result: exit code `0`; TypeScript check and Vite production build completed successfully.

Coverage includes unit tests for all eight primary rules, false-positive handling, redaction, unsupported/binary inputs, malformed structured text, bounded long lines, and Compose assignment deduplication. Task 4.1 adds regressions for quoted keys, multiple assignments on one line, literal dollar-sign passwords, misleading placeholder prefixes, legacy Dockerfile syntax, mixed literal/reference values, finding-limit coverage, and full-response redaction. It also includes analyzer-level status tests and Spring-context multipart integration tests for the risky, corrected, and regression fixture projects.

## Live API Verification

The two synthetic fixture projects were submitted through the real multipart endpoint:

```bash
curl -X POST http://localhost:8080/api/projects/analyze/files \
  -F "files=@application.properties" \
  -F "files=@.env;filename=.env" \
  -F "files=@Dockerfile" \
  -F "files=@docker-compose.yml" \
  -F "files=@.github/workflows/deploy.yml;filename=.github/workflows/deploy.yml" \
  -F "files=@config/app.py;filename=config/app.py" \
  -F "projectName=task-04-fixture"
```

Results are recorded in `api-summary.txt`, with full sanitized responses in `api-risky.json` and `api-corrected.json`. Task 4.1 correction details and regression results are recorded in `task-41-summary.txt`; the regression fixture was submitted through the same live endpoint with no credential literals in the response.

- Risky fixture: overall `FAIL`, `SECRETS` status `FAIL`, all eight `SECRET-001` through `SECRET-008` rules present.
- Corrected fixture: overall `WARNING` from unrelated Dockerfile/Compose warnings, `SECRETS` status `NOT_CHECKED`, `SECRET.REFERENCE_NOT_RESOLVED` present, and no literal-value `SECRET-0*` rules.
- Both responses list `SECRETS` in `implementedModules`.
- Both responses were checked for every synthetic credential value used in the fixtures; none were present.

## Redaction and Safety

- Rule findings use category-only evidence ending in `(value withheld)`.
- No raw or partially exposed credential values appear in findings, explanations, suggested actions, recommendations, limitations, errors, live responses, or this evidence directory.
- Detection is static and bounded. It does not authenticate, contact credential providers, validate secrets, execute uploaded files, or persist uploaded project content.

## Fixtures

- `backend/src/test/resources/secret-detection/risky/`: synthetic literal credentials across properties, `.env`, Dockerfile, Compose, workflow, and Python source files.
- `backend/src/test/resources/secret-detection/corrected/`: comparable files using environment, secret-store, and empty-fallback references.
- `backend/src/test/resources/secret-detection/regression/`: Task 4.1 edge cases for quoted keys, multiple assignments, literal dollar-sign passwords, misleading prefixes, legacy Dockerfile syntax, mixed references, and Compose pattern preservation.

## Limitations

- Pattern detection does not prove that a credential is real, valid, active, or currently exposed in production.
- External references are not resolved and are reported as `NOT_CHECKED`.
- Structured documents are scanned line by line rather than fully parsed.
- Processing is limited to 512,000 characters per file, 10,000 lines, 2,000 characters per line, and 40 findings per file.
- A passing static scan does not imply production readiness.
