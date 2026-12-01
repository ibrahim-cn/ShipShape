# Environment Analysis Fixtures

`risky/` and `corrected/` are comparable synthetic projects for Task 5 static environment configuration analysis.

- `risky/` intentionally contains malformed and duplicate dotenv declarations, an invalid variable name, an empty required variable, inconsistent example documentation, missing required and optional Compose `env_file` references, a dynamic `env_file` path, undeclared references, and required/default expressions.
- `corrected/` resolves those static problems with consistent non-sensitive examples, valid declarations, nested relative `env_file` paths, and external secret references. It intentionally retains one deployment-only required reference because runtime information is unavailable.
- All credential-like values are synthetic and must never appear in API responses, findings, evidence, or reports.
