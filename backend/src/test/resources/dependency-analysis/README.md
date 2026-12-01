# Dependency Analysis Fixtures

Synthetic projects for Task 8 static dependency manifest analysis. All dependency names, versions, and registry-like values are fictional. Nothing in these directories is installed, executed, or sent to a registry.

## risky

A Maven and npm project with deliberate reproducibility problems:

- `pom.xml` declares a SNAPSHOT dependency, a Maven version range, a direct dependency without a version, and two conflicting declarations of the same artifact.
- `package.json` declares floating ranges and repeats one dependency in two groups without an adjacent `package-lock.json`.

Expected module result: `DEPENDENCIES=FAIL`, with `DEP-002` and `DEP-004` warnings, `DEP-003` not checked, and `DEP-007` and `DEP-008` failures.

## corrected

The corrected counterpart supplies fixed Maven versions, a local POM property and local dependency management, and a consistent npm lockfile that pins supported ranges. Expected module result: `DEPENDENCIES=PASS` for all eight rules.

## regression

Independent directories exercise conservative coverage and rejected input:

- `inconsistent/`: lockfile root declarations and locked versions drift from the manifest.
- `legacy/`: an unsupported npm lockfile version.
- `workspace/`: npm workspace resolution outside directory-local comparison.
- `parent/` and `bom/`: external Maven version management that is not resolved.
- `malformed/`: a doctype and external-entity probe and duplicate npm dependency keys with synthetic markers.

Rejected or unsupported inputs are reported as `NOT_CHECKED` or `FAIL`; the synthetic markers and external path must never appear in API responses.
