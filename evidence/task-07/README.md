# Task 7 Evidence: Spring Boot Configuration Analysis

Task 7 registers `SPRING_CONFIG` through the existing multipart endpoint. The baseline was Task 6 (`42d6625`), with 242 backend tests. The implementation was validated in an isolated Git worktree.

## Verification

- Java 17 `mvn test`: **272 passed**, 0 failures, 0 errors, 0 skipped. All 242 baseline test identities passed, including the existing ignore integration check updated to expect the new module registration. The backend package built successfully.
- `npm ci` and `npm run build`: both passed.
- Live multipart requests returned HTTP 200 for the risky, corrected, regression, and boundary inputs. Risky `SPRING_CONFIG=FAIL`, corrected `SPRING_CONFIG=PASS`, and regression `SPRING_CONFIG=NOT_CHECKED`. The previously implemented analyzers continued to return findings. See [api-summary.txt](api-summary.txt).
- Live probes covered a host-only variable, an unsupported import, conflicting settings, malformed and tagged YAML, and an overlong input. Complete responses withheld the tested credential, fallback, import, and parser markers. Compiled-code review found no host lookup, network, execution, runtime loading, or persistence calls in the new analyzer and shared pipeline classes. The verification backend was stopped.

## Requirement-to-Test Traceability

| Requirement | Verification |
|---|---|
| `SPRING-001` profile coverage and isolation | `developmentAndTestSettingsDoNotEstablishProductionCoverage`, `evaluatesProdAndProductionCandidatesIndependently`, and `profilePropertiesOverrideBaseWithoutBorrowingSettingsFromOtherDirectories` |
| `SPRING-002` Actuator exposure | `flagsActuatorWildcardUnlessWebExposureIsExplicitlyDisabled`, `respectsActuatorExclusionsAndSupportedEndpointControls`, and `retainsActuatorWarningAndIncompleteCoverageForDifferentEndpoints` |
| `SPRING-003` H2 console | `flagsDevelopmentErrorLoggingSchemaAndCookieSettings` and both production multipart fixtures |
| `SPRING-004` error disclosure | `conflictingSchemaAndErrorAliasesStayUnchecked`, `laterApplicableYamlDocumentsOverrideEarlierOnesButOtherProfilesDoNot`, and both production fixtures |
| `SPRING-005` logging | Risky DEBUG/TRACE and SQL logging, corrected overrides, and `conflictingSameRankValuesStayUncheckedUnlessAnApplicableProfileOverridesThem` |
| `SPRING-006` schema changes | `warnsOnUpdateAndFailsDestructiveDdlModesWithoutReturningTheMode`, `conflictingSchemaAndErrorAliasesStayUnchecked`, and corrected `validate` override |
| `SPRING-007` cookie flags | `flagsDevelopmentErrorLoggingSchemaAndCookieSettings`, `unresolvedAncestorAndIndexedSettingsDoNotProduceFalsePasses`, and both production fixtures |
| Parsing, redaction, and limits | `SpringConfigParserTest`, `requestDocumentAndFindingLimitsReportIncompleteCoverage`, and regression, binary, overlong, and tagged multipart inputs |

## Live Reproduction

With the Java 17 backend running locally, run this from `backend/src/test/resources/spring-config-analysis/risky/`:

```bash
curl --fail --silent --show-error http://localhost:8080/api/projects/analyze/files \
  -F 'projectName=task-07-risky' \
  -F 'files=@Dockerfile' \
  -F 'files=@compose.yml' \
  -F 'files=@.gitignore.fixture;filename=.gitignore' \
  -F 'files=@.dockerignore' \
  -F 'files=@.env' \
  -F 'files=@.env.example' \
  -F 'files=@src/main/resources/application.properties;filename=src/main/resources/application.properties' \
  -F 'files=@src/main/resources/application-prod.yml;filename=src/main/resources/application-prod.yml' \
  -F 'files=@src/main/resources/application-dev.yaml;filename=src/main/resources/application-dev.yaml'
```

Repeat from `corrected/` with `projectName=task-07-corrected`. Use the supplied relative multipart filenames to preserve application-directory isolation. The [regression fixture](../../backend/src/test/resources/spring-config-analysis/README.md) uses separate directories for independent partial or ambiguous configuration.

## Semantics and Limitations

The analyzer evaluates supported `prod` and `production` candidates from uploaded files and literal profile selectors. Later applicable documents within one file override earlier ones, profile files override base files, and conflicts at one rank remain unresolved. It does not load external configuration, resolve placeholders or indexed property lists, reconstruct cross-directory loading order, or determine the active runtime profile, framework defaults, external Actuator access, or TLS termination. Coverage stays incomplete when relevant settings are missing or unsupported. Project-wide coverage also remains incomplete while other modules are unimplemented. Servlet multipart temporary spooling is unchanged.
