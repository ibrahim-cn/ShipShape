# Task 9 Evidence: Health and Reliability Analysis

Task 9 registers `HEALTH_RELIABILITY` through the existing multipart endpoint and adds seven static rules across Spring Boot configuration, Docker Compose, and Dockerfile inputs. The baseline was Task 8 with 312 backend tests. The implementation was validated in an isolated Git worktree without executing uploaded projects, running containers, resolving images, probing endpoints, or contacting external services.

## Verification

- Java 17.0.12 / Maven 3.9.14 `mvn test`: **335 passed**, 0 failures, 0 errors, 0 skipped. The suite includes the 312 baseline tests, 12 original health/reliability tests, and 11 duration regression cases. Five of the new cases reproduced defects before the fix; all passed after it.
- `us` and `ns` had been treated as milliseconds. ISO conversion also truncated fractions before checking positivity and the seven-day cap. Timing is now compared in exact nanoseconds; ISO durations are bounded before conversion and compound components are checked before multiplication and addition. The cases cover sub-millisecond values, equal durations across units, the cap plus one nanosecond, and inputs large enough to overflow an unchecked conversion.
- Java 17 `mvn -DskipTests package`: the backend executable jar built successfully.
- `npm ci` and `npm run build`: both passed; the production Vite bundle was generated without TypeScript errors.
- Live multipart requests returned HTTP 200 for the risky, corrected, regression, and limit probes. Risky `HEALTH_RELIABILITY=WARNING`, corrected `HEALTH_RELIABILITY=PASS`, and regression `HEALTH_RELIABILITY=NOT_CHECKED` with explicit parse-error coverage. See [api-summary.txt](api-summary.txt).
- The live responses contained all eight implemented modules and no `ANALYZER.ERROR` findings. Previously implemented analyzers continued to return their findings alongside the new module.
- Live redaction checks confirmed that synthetic Compose, Spring import, and oversized-input markers did not appear in complete responses. Unit tests additionally cover sensitive command, duration, role, and parser values.
- Development-only profiles are excluded from production overlay evaluation; a dedicated test covers a production sibling next to a development profile.
- The verification backend was stopped and the loopback port confirmed closed.

## Requirement-to-Test Traceability

| Requirement | Verification |
|---|---|
| `HEALTH-001` health endpoint exposure | `riskyFixtureReportsHealthReliabilityWarningsWithoutClaimingRuntimeHealth`, `correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile`, `placeholdersAndFrameworkDefaultsRemainUnresolved`, `developmentProfileSettingsDoNotContaminateProductionSiblings` |
| `HEALTH-002` readiness and liveness probes | `riskyFixtureReportsHealthReliabilityWarningsWithoutClaimingRuntimeHealth`, `correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile`, `placeholdersAndFrameworkDefaultsRemainUnresolved` |
| `HEALTH-003` health detail and component disclosure | `riskyFixtureReportsHealthReliabilityWarningsWithoutClaimingRuntimeHealth`, `correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile`, `malformedAndSensitiveValuesStayOutOfFindings` |
| `HEALTH-004` graceful shutdown | `riskyFixtureReportsHealthReliabilityWarningsWithoutClaimingRuntimeHealth`, `correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile`, `placeholdersAndFrameworkDefaultsRemainUnresolved` |
| `RELIABILITY-001` Docker healthcheck timing | `riskyFixtureReportsHealthReliabilityWarningsWithoutClaimingRuntimeHealth`, `correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile`, `regressionScopesRemainNotCheckedAndDoNotLeakImportedOrContainerValues`, `malformedAndSensitiveValuesStayOutOfFindings` |
| `RELIABILITY-002` health-based dependencies | `riskyFixtureReportsHealthReliabilityWarningsWithoutClaimingRuntimeHealth`, `correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile`, `dependencyOnUnknownTargetRemainsNotChecked` |
| `RELIABILITY-003` Compose resource limits | `riskyFixtureReportsHealthReliabilityWarningsWithoutClaimingRuntimeHealth`, `correctedFixturePassesAllSevenRulesAcrossSpringComposeAndDockerfile` |
| Missing, malformed, and unresolved inputs | `missingInputsAreNotACleanScan`, `regressionScopesRemainNotCheckedAndDoNotLeakImportedOrContainerValues`, `placeholdersAndFrameworkDefaultsRemainUnresolved`, `oversizedInputsAreBoundedAndReportedWithoutEchoingContent` |
| Redaction and bounded output | `malformedAndSensitiveValuesStayOutOfFindings`, `oversizedInputsAreBoundedAndReportedWithoutEchoingContent`, integration `assertSafe` checks, live marker checks |
| Pipeline registration, inventory, and prior modules | `riskyFixtureReportsHealthAndReliabilityWarningsWithExistingPipelineResults`, `correctedFixturePassesAllHealthRulesAndMarksRelevantFilesAnalyzed`, `regressionFixtureStaysNotCheckedAndExposesParseErrorsWithoutLeakingValues` |

## Live Reproduction

With the Java 17 backend running locally, run this from `backend/src/test/resources/health-reliability/`:

```bash
curl --fail --silent --show-error http://localhost:8080/api/projects/analyze/files \
  -F 'projectName=task-09-risky' \
  -F 'files=@risky/application-prod.yml;filename=application-prod.yml' \
  -F 'files=@risky/compose.yml;filename=compose.yml' \
  -F 'files=@risky/Dockerfile;filename=Dockerfile'
```

Repeat with `corrected/` and its `application-prod.properties`, `compose.yml`, and `Dockerfile` parts. For the regression directories, preserve the relative multipart filenames:

```bash
args=()
for path in \
  dev/application-dev.properties \
  imported/application-prod.yaml \
  container/compose.yml \
  container/Dockerfile; do
  args+=(-F "files=@regression/$path;filename=$path")
done
curl --fail --silent --show-error http://localhost:8080/api/projects/analyze/files \
  "${args[@]}" -F 'projectName=task-09-regression'
```

The [fixture README](../../backend/src/test/resources/health-reliability/README.md) describes each synthetic project. All configuration, command, and resource values are fictional.

## Semantics and Limitations

The analyzer evaluates only supplied static configuration. It does not prove that an application is healthy, that probes execute, that dependencies become healthy, or that Compose resource limits are enforced by a platform. Missing, imported, placeholder, unresolved, default-only, or malformed values remain `NOT_CHECKED` instead of being reported as passing.

Spring checks are scoped to directories containing an explicit `prod` or `production` profile; development-only files are not overlaid. Compose files are evaluated independently, and inherited or externally defined healthchecks are not resolved. Dockerfile `HEALTHCHECK NONE` remains `NOT_CHECKED`. Raw configuration values, commands, durations, and parser details are withheld from findings. Project coverage remains incomplete while `CI_CD` and `VULNERABILITIES` are unimplemented or other modules lack applicable input.
