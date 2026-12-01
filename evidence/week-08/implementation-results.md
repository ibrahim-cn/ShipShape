# Actual implementation results and conclusion

## Results

ShipShape runs locally as a React/TypeScript browser UI backed by a Java 17 Spring Boot API. Website Check reports reachability, upstream HTTP status, final HTTPS use, duration, and selected response headers. Standalone Dockerfile Analysis evaluates eight core rules and can flag unsupported syntax. Project Analysis accepts multiple files, retains normalized relative paths, and returns eight implemented static modules with findings and visible coverage gaps.

| Verified Week 7 result | Evidence and interpretation |
|---|---|
| **335 backend tests passed** (0 failures, errors, or skips); the JAR and frontend build succeeded. | [R02 and R03 record](../week-07/reproducibility.txt). |
| **8 browser scenarios passed** and reported zero uncaught browser errors. | [Browser replay](../week-07/reproducibility/browser-replay.txt). Website, Dockerfile, and project submissions were live. Intercepted responses exercised transport errors, invalid responses, and all six project statuses. |
| **7 multipart boundary checks passed.** | [Boundary evidence](../week-07/reproducibility/browser-replay.txt): 200 files plus name accepted; excess count or parts rejected; exact per-file and aggregate byte caps accepted, one byte over rejected. The replay retained exact 500-character ASCII and UTF-8 relative paths. |
| **6 reproducibility checks passed** (R01–R06). | [Snapshot record](../week-07/README.md#clean-snapshot-reproducibility). The 445-file source snapshot began with empty Maven/npm caches on an existing macOS host. Backend and frontend stopped after replay. |

The risky mixed fixture submitted 10 files and returned HTTP 200 with overall `FAIL`. The corrected mixed fixture submitted 11 files and returned HTTP 200 with overall `WARNING`: `DEPENDENCIES`, `HEALTH_RELIABILITY`, and `SECRETS` passed, while Compose, Dockerfile, and ignore warnings remained. Both exercised the eight modules, reported incomplete coverage, and withheld synthetic credential and source markers from the response and UI. An aggregate result evaluates the submitted files; it is not the test verdict or runtime readiness. See the [requirement matrix](requirements-traceability.md) for the seven scoped passes and two partial requirements.

## Technical limitations

- **Website checks:** Header validation is basic and limited to HSTS, CSP, and X-Content-Type-Options. The 10-second target was met in the Week 6 five-URL observation, not verified under load. The code validates DNS results and redirects but does not pin the connection to a validated address; controlled live DNS and timeout gaps remain.
- **Static project inputs:** Results apply only to supplied files and supported syntax. No image builds, healthcheck executions, runtime environment resolution, registry or vulnerability lookups, or Compose override merging are performed. The dependency module compares supported direct declarations and lock metadata; it does not resolve a full dependency graph or consult a vulnerability database. Unsupported or unresolved input can leave coverage incomplete.
- **Storage and scope:** The servlet can spool multipart parts temporarily; the application does not persist uploads. ZIP and GitHub repository intake, CI/CD analysis, vulnerability analysis, and AWS deployment were not implemented. The browser replay was local Chrome verification on the existing host, not a clean OS or cross-browser deployment test.

## Conclusion

The project turns bounded URL checks and static configuration analysis into a repeatable browser workflow, with actionable findings and an explicit record of what was not checked. The published Week 7 baseline satisfies the six original functional requirements and the scoped performance observation. Remaining security and reliability gaps limit the strength of those two non-functional claims; use the tool to guide deployment review alongside runtime verification.

## Future work

1. Close NFR-02 and NFR-03 with connection-stage destination enforcement and controlled tests for DNS, redirect, timeout, and malformed-response cases. Measure performance under representative load.
2. Extend static coverage where justified by requirements, including CI/CD analysis and a separately verified vulnerability data source. Keep unsupported inputs and incomplete checks explicit.
3. Evaluate deployment separately: confirm hosting choice, multipart limits, logging, timeout settings, and cloud costs before making an AWS or production claim.

See the [Week 9 demonstration plan](week-09-demo-plan.md) for the presentation sequence.
