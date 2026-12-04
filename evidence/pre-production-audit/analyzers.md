# Analyzer corrections and checks

- Red: `mvn -B -ntp -f backend/pom.xml -Dtest=AnalyzerAccuracyAuditTest test` compiled and reported six assertion failures, one for each A01–A06 in the [defect register](../../docs/pre-production-audit.md).
- Green/related: the same six tests plus `ComposeAnalysisServiceTest`, `DockerfileAnalysisServiceTest`, `EnvironmentConfigurationServiceTest`, `SecretDetectionServiceTest`, and `HealthReliabilityHardeningTest` passed **232/232** with no skipped tests. Only synthetic text was analyzed; no fixture commands ran.
- A07–A10 red: `-Dtest=AnalyzerAccuracyAuditTest,HealthReliabilityHardeningTest,VulnerabilityProjectAnalyzerTest test` ran 72 tests with four failures, one per defect. Green/related: `-Dtest=AnalyzerAccuracyAuditTest,Ignore*Test,SpringConfig*Test,Dependency*Test,NpmVersionSpecTest,HealthReliability*Test,Pipeline*Test,Vulnerability*Test,OsvAdvisoryClientTest test` passed **225/225** across 20 suites. OSV replies were injected fixtures.

## Eleven-module verification matrix

Checks below are scoped to static claims; rule accuracy is not a runtime guarantee. Existing rule tests were checked alongside the new independent fixtures.

| Module | Rule areas examined | Fresh evidence and boundaries |
|---|---|---|
| Website | Reachability vs. HTTP status; redirects, final HTTPS, elapsed thresholds, HSTS, CSP and nosniff | Baseline transport tests passed; contract and additional redirect tests in backend pass. Presence/basic values do not establish effective browser policy. |
| Dockerfile | `DOCKER-001`–`008`: FROM, pinning, effective user, workdir, startup, ADD/COPY, permissions and health; syntax coverage | 94 existing rule tests and A04. Base-image properties/registry are not queried; non-empty command is not runtime success. |
| Compose | `COMPOSE-001`–`010` plus env credential integration: mapping, image/build, privilege, identity, sockets, namespaces, ports, health, restart and mount scope | 36 existing tests plus A01–A03; Compose config never ran as part of analyzer testing. Static model excludes merged overrides, runtime mounts and exposure. |
| Secrets | `SECRET-001`–`008`: known token/private key markers, context assignments, connection credentials, defaults and build directives; redaction and scan limits | 17 existing tests plus A05; bounded patterns are neither exhaustive nor credential validation. |
| Environment | `ENV-001`–`008`: declarations, scope and empty required values, sample consistency, `env_file`, duplicates, references and names | 22 existing tests plus A06. Dynamic/profile expressions and Dockerfile shell/continuations are not fully modeled. |
| Ignore | `IGNORE-001`–`006`: Git and Docker policy validity, sensitive paths, generated output, clutter and required inputs | 24 tests across matcher/service/integration. Scoped path probes and bounded glob policy, not Git index inspection or BuildKit context execution. |
| Spring configuration | `SPRING-001`–`007`: profile resolution, management access, console, errors/logging, DDL and cookies | 30 parser/service/API tests. Production candidates are inferred from uploaded siblings only; unresolved defaults and external imports are not runtime coverage. |
| Dependency manifests | `DEP-001`–`008`: structure, npm lock availability/consistency/version pins, Maven SNAPSHOT/ranges/version resolution and duplicates | 40 parser/service/API/SemVer tests and A08. No remote POM/BOM, package scripts, or installed graph. |
| Health/reliability | `HEALTH-001`–`004`, `RELIABILITY-001`–`003`: exposure, probes, disclosure, shutdown, timing, upstream health dependencies and resources | 92 service/API tests after A09 and added management-port and probe boundaries. Static settings do not prove availability. |
| CI/CD | `CICD-001`–`009` and support findings: validation, permissions, references, script/credential patterns, timeouts, trigger and deployment gating | 13 service/API tests and A07. No uploaded pipeline executed. Sampled recognized commands; external actions, dynamic conditions and approvals are not resolved. |
| Dependency vulnerabilities | `VULN-001`/`002`, opt-in/allowlist, direct coverage, response budget, lookup failures and inventory | 18 client/service/API tests including A10 with local fake transport; no live check of uploaded coordinates. Deployment default remains disabled. |

- A11–A12: trusted Compose v2 `config` normalized two synthetic explicit-address dynamic ports and a Windows drive path. The new accuracy tests failed at first; after corrections they passed in the 582-test clean suite.
- Deferred analyzer edge cases: Dockerfile archive evidence still uses a filename heuristic for an already advisory ADD check. Secret heuristics can overmatch key-name substrings or miss uncommon expression and quoting forms. Findings are advisory and constrained to rule scope.
