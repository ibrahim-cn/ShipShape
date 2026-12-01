# Health and Reliability Fixtures

Synthetic projects for Task 9 static health and reliability analysis. All hosts, commands, credentials, durations, and resource values are fictional. Nothing in these directories is executed, built, or contacted at runtime.

## risky

A Spring Boot, Compose, and Dockerfile project with deliberate configuration problems:

- `application-prod.yml` disables probes, exposes detailed health responses with components, and selects immediate shutdown.
- `compose.yml` has a short healthcheck timeout with zero retries, disables the database healthcheck while another service requires it to be healthy, and omits usable resource limits.
- `Dockerfile` declares a healthcheck whose timeout exceeds its interval and sets zero retries.

Expected module result: `HEALTH_RELIABILITY=WARNING` across all seven rules, including `HEALTH-002`, `HEALTH-004`, `RELIABILITY-001`, `RELIABILITY-002`, and `RELIABILITY-003` warnings.

## corrected

The corrected counterpart supplies health-only Actuator exposure, disabled detail and component disclosure, graceful shutdown with a bounded timeout, usable Compose and Dockerfile healthcheck timing, health-based dependencies, and explicit CPU/memory/PID limits. Expected module result: `HEALTH_RELIABILITY=PASS` for all seven rules.

## regression

Independent directories exercise conservative coverage and rejected input:

- `dev/`: a development-only Spring profile must not be treated as a production candidate.
- `imported/`: a production candidate with an unresolvable external import remains `NOT_CHECKED`.
- `container/`: malformed Compose input yields an explicit parse error, while a Dockerfile healthcheck set to `NONE` remains `NOT_CHECKED`.

Rejected or unresolved inputs are reported as `NOT_CHECKED` or a parse error; synthetic values and command text must never appear in API responses.
