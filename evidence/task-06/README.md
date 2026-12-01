# Task 6 Evidence: Ignore File Analysis

Task 6 registers `IGNORE` in the existing multipart endpoint. The baseline was Task 5 (`59bb5e7`), with 216 backend tests. The task was implemented in an isolated Git worktree; the original working tree was preserved.

## Verification

- Java 17 `mvn test`: **242 tests passed**, 0 failures, 0 errors, 0 skipped, including the 216 baseline tests and 26 additions. The backend package also built successfully.
- `npm ci` and `npm run build`: both passed in the isolated worktree.
- Live loopback health and multipart requests returned HTTP 200. Both fixtures returned all six ignore rule IDs and retained Dockerfile, Compose, Secrets, and Environment findings. See [api-summary.txt](api-summary.txt) for rule counts.
- The risky fixture failed because an uploaded sensitive-path candidate remained in the selected Docker context. The corrected fixture eliminated all `IGNORE` warnings and failures. Its nested source scope has no applicable dependency/output paths, so `IGNORE-004` remains `NOT_CHECKED` there.
- Missing and malformed policies, an overlong line, unsafe contexts, and an unuploaded host file were checked live. Complete responses omitted the six tested synthetic values, pattern strings, and error/path markers. Compiled-code review found no host IO, environment lookup, process execution, network, or upload persistence calls in the affected analyzer/pipeline classes. The verification backend was stopped.

## Requirement-to-Test Traceability

| Requirement | Verification |
|---|---|
| `IGNORE-001` root and nested Git policy | `deeperGitPolicyWinsButDoesNotApplyToSiblingDirectories`, `aGitChildCannotReopenAnExcludedParent`, and both multipart fixtures |
| `IGNORE-002` build-context scoping and Dockerfile-specific precedence | `resolvesRelativeComposeContextAndDockerfileOutsideItWithoutMixingBuilds`, `malformedDockerfileSpecificPolicyDoesNotFallBackToTheRootPolicy`, `aValidEmptyDockerfileSpecificPolicyOverridesAnExcludingRootPolicy` |
| `IGNORE-003` exposed sensitive paths and public examples | `intentionallyPublicDotenvExamplesDoNotCountAsCredentialCandidates`, risky `FAIL` and corrected `PASS` |
| `IGNORE-004` dependency and output paths | Manifest-probe warnings in the risky fixture; passing root and Docker scopes plus explicit unchecked nested scope in the corrected fixture |
| `IGNORE-005` repository and local clutter | Risky warnings and corrected passes in Git and Docker scopes |
| `IGNORE-006` excluded required inputs | `matchesLiteralCopyAndAddButNotOtherStagesOrUnknownInputs`, nested Git precedence test, and both multipart fixtures |
| Limits and redaction | `IgnorePatternMatcherTest`, `matchingAndFindingBudgetsReportIncompleteCoverage`, malformed, binary, overlong, and unsafe multipart tests |
| Shared pipeline regression | `classifiesIgnorePoliciesBeforeDockerfileVariants`, `dockerfileSpecificPolicySupportsPresenceCheckWithoutBeingParsedAsADockerfile`, and both multipart fixtures |

## Live Reproduction

With the Java 17 backend running locally, run this from `backend/src/test/resources/ignore-analysis/risky/`:

```bash
curl --fail --silent --show-error http://localhost:8080/api/projects/analyze/files \
  -F 'projectName=task-06-risky' \
  -F 'files=@.gitignore.fixture;filename=.gitignore' \
  -F 'files=@src/.gitignore.fixture;filename=src/.gitignore' \
  -F 'files=@.dockerignore' \
  -F 'files=@Dockerfile.prod.dockerignore' \
  -F 'files=@Dockerfile.prod' \
  -F 'files=@compose.yml' \
  -F 'files=@.env' \
  -F 'files=@.env.example' \
  -F 'files=@package.json' \
  -F 'files=@src/main.js;filename=src/main.js'
```

Repeat from `corrected/` with `projectName=task-06-corrected`. The `.fixture` suffix prevents Git from using test patterns as actual project ignore rules; the request filename preserves the policy name for analysis.

## Limitations

Only uploaded paths and representative probes are evaluated. Git index, history, global excludes, and case-insensitive settings are not read. Compose overrides, dynamic/remote contexts, unsupported patterns, and non-literal Docker inputs are not evaluated. A single `COPY` or `ADD` directory operand does not establish which descendants are individually required. Project-wide coverage remains incomplete while other analyzers are unimplemented. Servlet multipart temporary spooling is unchanged.
