# Task 8 Evidence: Dependency Manifest Analysis

Task 8 registers `DEPENDENCIES` through the existing multipart endpoint and adds offline Maven and npm dependency rules. The baseline was Task 7 with 272 backend tests. The implementation was validated in an isolated Git worktree without executing uploaded manifests or invoking Maven, npm, registries, or build tools.

## Verification

- Java 17 `mvn test`: **312 passed**, 0 failures, 0 errors, 0 skipped. All 272 baseline test identities passed, including the two existing integration checks updated to expect the new module registration; 40 dependency-analysis tests were added.
- Java 17 `mvn -DskipTests package`: the backend jar built successfully.
- `npm ci` and `npm run build`: both passed.
- Live multipart requests returned HTTP 200 for the risky, corrected, regression, real-lockfile, XXE, and binary probes. Risky `DEPENDENCIES=FAIL`, corrected `DEPENDENCIES=PASS`, and regression `DEPENDENCIES=FAIL` with bounded coverage gaps. The previously implemented analyzers continued to return findings. See [api-summary.txt](api-summary.txt).
- The corrected fixture and the repository's own `frontend/package.json` plus lockfile passed all applicable dependency checks. Live lock coverage included v2 regression input, v3 fixture input, and a rejected unsupported v4 lockfile.
- Live security probes confirmed that a DOCTYPE/external-entity POM produced a parse error without exposing the external path, random binary input stayed unsupported, and complete responses omitted every tested dependency name, version, property, and marker.
- Compiled-code review found no process execution, network, host filesystem, environment lookup, registry, Maven, or npm call in the dependency parser, service, version comparator, or analyzer. XML feature strings are parser configuration only.
- The verification backend was stopped and the loopback port confirmed closed.

## Requirement-to-Test Traceability

| Requirement | Verification |
|---|---|
| `DEP-001` structure and parser limits | `blocksDoctypesExternalEntitiesAndDeepOrLargeXml`, `rejectsUnsupportedOrStructurallyInvalidLockfiles`, `malformedManifestStructureFailsWithoutPartialValues`, `projectEntryLimitPreventsUnboundedAnalysis` |
| `DEP-002` npm lockfile availability | `npmMissingLockfileWarnsForDependenciesAndDoesNotFlagRangesWhenLockIsConsistent`, `lockOnlyUnsupportedManagersAndBinaryInputsAreReportedAsCoverageGaps` |
| `DEP-003` npm consistency | `npmLockfileDriftAndLockedVersionMismatchFailConsistency`, `npmRangesPassWhenEverySupportedLockfileFormatPinsThem`, `optionalAndPeerResolutionsWithoutInstalledEntriesStayNotChecked` |
| `DEP-004` npm reproducibility | `npmMissingLockfileWarnsForDependenciesAndDoesNotFlagRangesWhenLockIsConsistent`, `npmRangesPassWhenEverySupportedLockfileFormatPinsThem`, `comparesExactCaretTildeComparatorWildcardAndHyphenRanges` |
| `DEP-005` Maven SNAPSHOT versions | `riskyMavenVersionsAndConflictsAreReportedWithoutReturningValues`, `mavenLocalManagementAndPropertyResolutionAvoidFalseFailures` |
| `DEP-006` Maven dynamic versions | `riskyMavenVersionsAndConflictsAreReportedWithoutReturningValues`, `mavenLocalManagementAndPropertyResolutionAvoidFalseFailures` |
| `DEP-007` Maven version availability | `mavenLocalManagementAndPropertyResolutionAvoidFalseFailures`, `parentBomAndProfileManagedVersionsRemainNotChecked`, `unresolvedMavenPropertiesAndCyclesStayNotChecked` |
| `DEP-008` duplicates and conflicts | `npmDuplicateAndConflictingDeclarationsAreDistinguished`, `duplicateJsonDependencyKeysAreRejectedWithoutPartialComparison`, `riskyMavenVersionsAndConflictsAreReportedWithoutReturningValues` |
| Directory scoping and unsupported modes | `directoryScopesRemainIsolated`, `workspacesOverridesBundledDeclarationsAndPrivateSourcesStayNotChecked` |
| Redaction | `findingsWithholdDependencyVersionsPropertiesAndRegistrySources`, `returnsNoPartialDataForRejectedInputs`, live marker checks |
| Package inventory | `reportsSupportedManifestInventoryStatuses`, `usesOnlyParsedSupportedFilesForTheFindingsStream` |

## Live Reproduction

With the Java 17 backend running locally, run this from `backend/src/test/resources/dependency-analysis/`:

```bash
curl --fail --silent --show-error http://localhost:8080/api/projects/analyze/files \
  -F 'projectName=task-08-risky' \
  -F 'files=@risky/pom.xml;filename=pom.xml' \
  -F 'files=@risky/package.json;filename=package.json'
```

Repeat with `corrected/` and its `pom.xml`, `package.json`, and `package-lock.json` parts. For the regression directories, preserve the relative multipart filenames:

```bash
args=()
for path in \
  inconsistent/package.json inconsistent/package-lock.json \
  legacy/package.json legacy/package-lock.json \
  workspace/package.json workspace/package-lock.json \
  parent/pom.xml bom/pom.xml malformed/pom.xml malformed/package.json; do
  args+=(-F "files=@regression/$path;filename=$path")
done
curl --fail --silent --show-error http://localhost:8080/api/projects/analyze/files \
  "${args[@]}" -F 'projectName=task-08-regression'
```

The [fixture README](../../backend/src/test/resources/dependency-analysis/README.md) describes each synthetic project. All dependency values are fictional.

## Semantics and Limitations

The analyzer groups manifests by uploaded parent directory and compares only direct declarations with supplied lock metadata. Maven property resolution is limited to same-POM values; parent POMs and imported BOMs remain `NOT_CHECKED`. npm lockfile versions 1, 2, and 3 are supported for direct comparison; workspaces, overrides, bundled dependencies, linked/aliased entries, unsupported sources, and version 4 remain incomplete. No dependency graph is installed or resolved, no registry or artifact is queried, and no uploaded file is executed. Overall project coverage remains incomplete while other modules are unimplemented or lack applicable input. Servlet multipart temporary spooling is unchanged.
