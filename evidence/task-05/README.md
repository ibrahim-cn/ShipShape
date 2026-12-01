# Task 5 Evidence: Static Environment Configuration Analysis

Task 5 adds `EnvironmentConfigurationService` and `EnvironmentProjectAnalyzer` to the existing multipart endpoint. It uses the shared project context, findings, file inventory, and coverage reporting. Task 4.1's verified baseline was 180 backend tests. At resumption, the analyzer and both fixture sets were present, but 5 of 50 focused tests were failing. The completed implementation corrects Compose `required: false`, declaration scoping and example pairing, and per-file and project-wide bounds.

## Verification

- Java 17 `mvn test`: **216 passed**, 0 failures, 0 errors, 0 skipped (`BUILD SUCCESS`). This includes 22 environment service tests, 6 analyzer tests, 6 Spring-context multipart environment tests, and 2 new shared pipeline/input tests. The 23 existing Task 4.1 secret regression tests still pass.
- Frontend `npm run build`: exit 0; TypeScript and Vite production build succeeded.
- Packaged backend started on loopback. Health and all multipart verification requests returned HTTP 200. The backend was stopped and port 8080 verified closed afterwards.
- Complete responses were checked for fixture values, credentials, fallbacks, custom errors, raw source lines, and unresolved paths. No tested marker was returned. A variable set only in the backend process environment still produced an undeclared-reference warning. Unsafe `env_file` paths were not resolved, and an existing file that was not uploaded did not satisfy the rule.

## Requirement-to-Test Traceability

| Requirement | Verification | Fixture or case |
|---|---|---|
| `ENV-001` dotenv syntax | `validDotenvSyntaxProducesStructureAndDeclarationFindings`, `malformedDotenvLinesDoNotExposeContent`, `dotenvCommentsAndSingleQuotesDoNotCreateReferences` | Risky malformed line; corrected valid assignments |
| `ENV-002` scoped references | `servicesAndProfilesAreNotMatchedAcrossScopes`, `referenceScopesDoNotUseSiblingFilesOrProfileOverridesForBaseDocuments`, `sourceReferencesAreRecognizedForCommonRuntimes` | Compose service isolation, Spring profiles, Java/JS/TS/Python, corrected deployment-only variable |
| `ENV-003` required empties | `emptyVariableFailsOnlyWhenARequiredReferenceUsesIt`, `profileSpecificPropertiesPreferMatchingDeclarations` | Risky empty declaration; corrected non-empty input and scoped override |
| `ENV-004` example comparison | `exampleConsistencyDetectsMissingDocumentationAndDrift`, `exampleDeclarationsDoNotProveRuntimeDeclarations` | Risky differing names; corrected adjacent pair |
| `ENV-005` Compose files | `nestedRelativeEnvFilePathsResolveWithinUploadedProject`, `missingRequiredOptionalAndDynamicEnvFilesAreDistinguished`, `envFileAnalysisRejectsUnsafePathsAndNeverUsesUnuploadedFiles` | Missing required/optional, dynamic, unsafe, binary, and uploaded nested targets |
| `ENV-006` duplicates | `duplicatesWithinOneFileAreReportedButCrossFileOverridesAreAllowed` | Risky repeated key; corrected profile variant |
| `ENV-007` expression forms | `composeAndSpringSyntaxAreClassifiedWithoutExposingValues`, `composeLiteralEscapesAndNestedFallbacksAreNotTreatedAsResolvedRuntimeValues` | Plain, required, defaults, escaped and nested references |
| `ENV-008` invalid names | `invalidVariableNamesAreReportedOnlyForDotenvSyntax` | Risky invalid name; corrected valid keys |
| Coverage and bounds | `unsupportedEnvironmentInputIsNotReportedAsPass`, `boundedProcessingReportsIncompleteCoverage`, `projectFindingLimitPreservesEarlierFindingsAndMarksCoverageIncomplete`, `entryBudgetDoesNotTreatTruncatedReferencesAsDeclared`, `yamlNestingAndContentLimitsCannotBeReportedAsSuccessfulParses` | Unsupported input, parser and finding caps, truncation notices |
| Multipart redaction and regression | `riskyFixtureReturnsEnvironmentFindingsThroughRealSpringContext`, `correctedFixtureResolvesStaticProblemsWithoutForcingPass`, `yamlParseErrorsKeepOriginalInputOutOfFullResponse`, `secretOnlyFileIsStillMarkedAnalyzed` | Complete responses, safe parser errors, and the existing secret module |

## Live Reproduction

Run the backend locally using Java 17. From `backend/src/test/resources/environment-analysis/risky`, submit the synthetic files through the shared endpoint:

```bash
curl --fail --silent --show-error http://localhost:8080/api/projects/analyze/files \
  -F 'projectName=task-05-risky' \
  -F 'files=@.env;filename=.env' \
  -F 'files=@.env.example;filename=.env.example' \
  -F 'files=@docker-compose.yml' \
  -F 'files=@application.properties' \
  -F 'files=@application.yml' \
  -F 'files=@Dockerfile' \
  -F 'files=@App.ts'
```

Repeat from `corrected/` with `projectName=task-05-corrected` and the two additional parts `-F 'files=@.env.production;filename=.env.production'` and `-F 'files=@config/app.env;filename=config/app.env'`. The explicit relative multipart filename is required for the nested path match. Results and rule statuses are in [api-summary.txt](api-summary.txt).

## Limitations

This is a static check of uploads. It recognizes common syntax and simple profile selectors, but it does not merge Compose files, determine the active deployment profiles or actual environment, resolve nested fallbacks or external secret stores, reproduce full source/build semantics, or apply production-specific Spring checks. `coverageComplete` stays false while the remaining shared modules are unimplemented. The servlet container may spool multipart parts to temporary storage before application code reads them.
