# Demonstration and portfolio

**Portfolio description:** ShipShape is a Java 17 and React pre-deployment readiness checker. It combines SSRF-hardened website checks with isolated static analyzers for container, configuration, dependency and pipeline inputs. Its dashboard explains findings, displays what could not be checked, and exports a bounded JSON report. Verified Docker Compose packaging and a read-only GitHub Actions pipeline make the project reproducible; an AWS architecture is prepared separately.

## Rehearsal

From a trusted checkout run `docker compose up --build --wait` and open `http://127.0.0.1:4173`. The [system smoke script](../deployment/final-smoke.py) builds two synthetic project fixtures from tracked test inputs. To prepare ZIPs for the interactive demo, run this from the repository root; files go into the current directory, and are created only if absent:

```sh
python3 - <<'PY'
from runpy import run_path
from zipfile import ZipFile, ZIP_DEFLATED

fixture = run_path('deployment/final-smoke.py')['fixture']
for variant, risky in [('risky', True), ('corrected', False)]:
    with ZipFile(f'shipshape-{variant}-demo.zip', 'x', ZIP_DEFLATED) as archive:
        for name, content in fixture(risky).items():
            archive.writestr(name, content)
PY
```

1. **Website check:** Show a public URL you are allowed to check, or use the [recorded result](../evidence/week-07/website.png) when offline. Show a blocked loopback URL returning HTTP 400. Explain per-hop address pinning and the finite request budget.
2. **Risky project:** Upload `shipshape-risky-demo.zip`. Explore secret and pipeline warnings, healthcheck timing and dependency findings. No uploaded command is executed. Point out the critical blocker and provisional score.
3. **Corrected project:** Upload `shipshape-corrected-demo.zip`. Compare [recorded results](../evidence/final-system/system-results.json): the overall verdict moves from `FAIL` to `WARNING`; secrets, dependency declarations and health/reliability move to `PASS`. Unresolved settings, hosted pipeline safeguards and default-disabled OSV keep coverage incomplete. Expand a recommendation and download JSON.
4. **Delivery:** Show the [deployment diagram and estimate](aws-deployment.md), [hosted workflow](../evidence/github-actions/) and [system evidence](../evidence/final-system/). Shut down with `docker compose down`.

## Presentation outline (six minutes)

| Time | Topic |
|---|---|
| 0:00–0:45 | Problem, original requirements, and purpose of pre-deployment checks. |
| 0:45–1:30 | React → same-origin API → isolated analyzer workers. Explain which checks are static. |
| 1:30–2:15 | Pinning, redirect validation, upload limits, cancellation and redaction. |
| 2:15–4:15 | Demonstrate risky versus corrected results, coverage, score and export. |
| 4:15–5:15 | Show one GitHub Actions run, healthy containers and actual test counts. |
| 5:15–6:00 | Explain the proposed AWS architecture, costs, approval gate and remaining limitations. |

Use the [requirement matrix](../evidence/week-08/requirements-traceability.md) and [release screenshot](../evidence/final-system/dashboard.png) for the report. The earlier report PDFs are retained separately. Local measurements do not establish cloud capacity or security.
