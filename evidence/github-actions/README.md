# Build and verification workflow

[`Verify ShipShape`](../../.github/workflows/verify.yml) runs on pull requests to `main` and pushes to `main` and its initial verification branch. It uses read-only contents permissions, pinned official actions, a 15-minute job limit, lockfile-based caching, and no deploy secrets. The workflow builds and tests the backend and frontend, builds and smoke-tests the two containers, and uploads only the JAR and frontend bundle on push. It does not publish container images.

Local verification: Java 17 clean verify **563 tests across 48 suites**, zero failures/errors/skips, plus the production browser smoke on Compose. ShipShape's self-scan checked recognized build/test commands, permissions, pinned actions, trigger policy, credential patterns and timeouts. It exposed a false credential finding for checkout's literal `persist-credentials: false`; the corrected scanner and regression preserve detection of non-boolean credential-like values. Unsupported workflow behavior remains `NOT_CHECKED`.

Hosted [feature run 47278132671](https://github.com/ibrahim-cn/ShipShape/actions/runs/47278132671) passed all gates at `5af5d48`, including artifact upload. [The first main run](https://github.com/ibrahim-cn/ShipShape/actions/runs/47278554897) failed in the backend verification step. Public annotations exposed only the exit status; authenticated logs were unavailable. The failure is not treated as a passing run. Final validation will check the latest hosted result and record any remaining instability.

The subsequent [main run 47279778775](https://github.com/ibrahim-cn/ShipShape/actions/runs/47279778775) passed at `365ab85`. The underlying cause of the earlier failed run is unconfirmed. CI now emits bounded failed test identifiers when available, without publishing exception text or request dumps.

The [final-system feature run 47280371378](https://github.com/ibrahim-cn/ShipShape/actions/runs/47280371378) and [main run 47280714666](https://github.com/ibrahim-cn/ShipShape/actions/runs/47280714666) passed at `3d6a929`, including consolidated API checks, the browser workflow and artifact upload.
