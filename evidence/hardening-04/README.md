# Hardening 04 — Dockerfile analyzer reliability verification

Baseline: published `main` at `0d9602e7ce543ee50738baaaa15117f7bf0fd32c` (410 backend tests, 39 suites).

Implementation branch: `fix/dockerfile-analysis`, based on `0d9602e`.

## Defect resolution

| Defect | Resolution | Regression evidence |
|---|---|---|
| D1 unbraced variables | Added escaped-aware `$NAME` and `${NAME}` detection for `FROM` and `USER`. An escaped `\$` remains literal. | `unbracedVariableBaseImageIsNotChecked`, `unbracedVariableBaseImageWithTagIsNotChecked`, `unbracedVariableUserIsNotChecked`, `escapedVariableReferenceIsTreatedAsLiteral` |
| D2 broad COPY parsing | Added flag, JSON, shell-quoted, multiple-source, relative-destination, and `--from` operand handling. | `broadCopyWithOwnershipFlagWarns`, `broadCopyWithRelativeDestinationWarns`, `broadCopyJsonFormWarns`, `broadCopyWithMultipleSourcesWarns`, `broadCopyWithShellQuotesWarns`, `copyFromStageWithBroadOperandsDoesNotWarnAsContextCopy` |
| D3 bare healthcheck | A `HEALTHCHECK CMD` with no following command now warns, including with options. | `bareHealthcheckCmdWarns`, `healthcheckCmdWithOptionsButNoCommandWarns` |
| D4 heredocs | Skip detected bodies and report `DOCKER.SYNTAX` `NOT_CHECKED`. Recognize quoted, escaped, spaced, tab-stripping and multiple delimiters. Detected malformed and unterminated heredocs stop further parsing. | `heredocBodyDoesNotCreateFakeStages`, `escapedHeredocDelimiterSkipsBody`, `spacedHeredocDelimiterSkipsBody`, `multipleHeredocsSkipEachBody`, `literalMetadataDoesNotConsumeLaterInstructions` |
| D5 continuation comments/blanks | Full-line comments and blank lines inside a continuation are skipped. | `commentAndBlankLineInsideContinuationAreIgnored` |
| D6 zero-padded root | `root` and all-zero numeric users, including zero-padded forms, are treated as root. | `zeroPaddedNumericRootUserWarns`, `zeroPaddedNumericNonRootUserPasses` |
| D7 dangerous permissions | Detection is segment-aware and covers `--recursive`, `+rwx`, `ugo+rwx`, shell boundaries, and `COPY`/`ADD` `--chmod`. Arbitrary shell text remains out of scope. | `longRecursiveChmodWarns`, `symbolicPlusRwxChmodWarns`, `symbolicUgoPlusRwxChmodWarns`, `chmodAfterShellBoundaryWarns`, `copyChmodPlusRwxWarns`, `chmodTextMentionDoesNotWarn`, `chmodTextInsideQuotedShellStringDoesNotWarn` |
| D8 project Dockerfile input errors | Blank or Unicode-whitespace-only project Dockerfiles produce `DOCKERFILE.EMPTY` (`FAIL`); oversized files produce `DOCKERFILE.LIMIT` (`NOT_CHECKED`); both are `PARSE_ERROR` in the inventory. `ProjectAnalysisService` includes modules with `PARSE_ERROR` files in `incompleteModules`. Standalone HTTP 400 validation is preserved. | `blankDockerfileFailsWithDeterministicFinding`, `oversizedDockerfileIsNotCheckedAndMarksCoverageIncomplete`, `projectAnalysisAppliesCorrectedDockerfileRules` |

The optional ADD diagnostics extension was deferred as approved. `DOCKERFILE.ERROR` remains reserved for unexpected analyzer exceptions.

Final review also checked JSON-escaped COPY sources, here-strings, arithmetic shifts, shell comments, and explicit permission changes after assignments or control words. The permission rule reads command prefixes and leading flags iteratively; filenames and comments are not mode flags.

## Verification results

| Check | Actual result |
|---|---|
| Before-fix focused regressions | `ProjectAnalysisServiceTest`: 3 failures; `DockerfileAnalysisServiceTest`: 20 failures among the 24 initial new tests, with 4 initial tests passing |
| Focused suite after fixes | 3 consecutive runs, 109 passed each (Project 15, Dockerfile 94), 0 failures/errors/skips |
| Java 17.0.12 `mvn -B -ntp clean verify` | 453 passed across 39 suites, 0 failures/errors/skips; BUILD SUCCESS |
| Packaged Spring Boot JAR | 22 MB executable JAR built; manifest starts `com.shipshape.backend.BackendApplication`; changed service and analyzer classes are present |
| `npm ci` and `npm run build` | 24 packages installed from the committed lockfile; production bundle built successfully |
| Production-bundle browser check | Headless Chrome loaded the built bundle against the packaged backend. Standalone analysis rendered all 9 findings, including `Base Image Tag`, `Final Stage User`, `COPY and ADD Usage`, `Health Check`, and `Unsupported Syntax`. A real multipart project upload rendered 2 inventory entries, 10 module summaries, 43 findings, Dockerfile inventory `ANALYZED`, and incomplete coverage. No page, console, or request errors. |
| HTTP boundaries | Standalone valid request: HTTP 200, `WARNING`. Standalone ASCII or Unicode whitespace-only: HTTP 400, `Dockerfile content is required`. Standalone oversized: HTTP 400, `Dockerfile content is too large`. Project ASCII or Unicode whitespace-only: HTTP 200, `FAIL`, `DOCKERFILE.EMPTY`, `PARSE_ERROR`. Project oversized: HTTP 200, `NOT_CHECKED`, `DOCKERFILE.LIMIT`, `PARSE_ERROR`. |
| `git diff --check` | Clean, exit 0 |
| Pre-integration preservation | 12 worktrees present; the 11 pre-existing worktrees matched their baseline HEAD and status. Default Git status groups two PDFs under one `report/` entry. With `-uall`, there are 92 files (4 modified and 88 untracked). All 92 paths match the Hardening 03 manifest; all modes and file SHA-256 hashes match the Task 5 checkpoint. |

The full suite grew from 410 to 453 tests: 41 new Dockerfile tests and 2 new project tests.

## Limits and scope

- Detected heredocs are skipped, not analyzed. A malformed or unterminated detected heredoc makes the rest of the file unresolved.
- Arbitrary shell scripts are not interpreted, including `sh -c 'chmod 777 ...'`. Broad-permission detection covers the explicit patterns listed above.
- No Dockerfile is executed, built, or sent to a registry. No container runtime, shell, network, or AI service is invoked.
- ADD diagnostics remain deferred. Registry/digest lookup, inherited base-image configuration, ARG/ENV resolution, Windows escape directives, `.dockerignore` rule evaluation, and binary Dockerfile handling remain out of scope.
- **NFR-02 and NFR-03 remain PARTIAL.** This change does not establish production egress, load, or timeout behavior.

## Artifacts

- `focused-run-1.txt`, `focused-run-2.txt`, `focused-run-3.txt` — focused suite logs.
- `clean-verify.txt` — full clean verify log.
- `frontend-build.txt` — production frontend build log.
- `jar-verification.txt` — JAR manifest and changed-class listing.
- `browser-result.json`, `browser-dockerfile.png`, `browser-project.png` — production-bundle browser check.
- `request-standalone-valid.json`, `request-unicode-blank.json`, `http-standalone-valid.json`, `http-standalone-blank.json`, `http-standalone-oversized.json`, `http-standalone-unicode-blank.json` — standalone HTTP checks.
- `http-project-blank.json`, `http-project-oversized.json`, `http-project-unicode-blank.json` — project boundary checks.
- `diff-check.txt`, `preservation.txt` — repository hygiene and preservation checks.
