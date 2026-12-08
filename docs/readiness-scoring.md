# Static project readiness score

The project dashboard reports a score from 0 to 100 and a separate module coverage percentage. The backend API and its overall status remain authoritative and unchanged; standalone website and Dockerfile results are not scored.

| Status | INFO | LOW | MEDIUM | HIGH | Unspecified or other |
|---|---:|---:|---:|---:|---:|
| WARNING | 2 | 3 | 8 | 15 | 5 |
| FAIL | 12 | 12 | 20 | 35 | 20 |

Start at 100 and subtract the largest penalty per `(module, rule ID)`. If a rule ID is absent, use its finding name. Clamp to zero and cap at 30 if any distinct rule has a high-severity failure. No status awards points. A high-severity failure is a critical blocker; an analysis error is a gap, not proof of a deployment failure. The strongest findings provide up to three next actions; when coverage is incomplete a separate coverage action may follow.

Coverage is the whole percentage (rounded down) of applicable modules with known outcomes, at least one conclusive finding, and no unresolved finding or reported module gap. Known module outcomes are `PASS`, `WARNING`, and `FAIL`. `NOT_APPLICABLE` modules are excluded; unavailable, unimplemented, unchecked and error modules remain in the denominator. A provisional score is shown for partial coverage; no score is shown when there is no conclusive evidence or no applicable module. A provisional 100 describes only the evaluated evidence and is not a deployment recommendation.

Verification: `npm test` exercises complete and unavailable scores, deduplication, critical cap, partial coverage, and lower bound. The production [browser smoke](../frontend/tests/smoke.py) checks that a provisional score and module coverage are displayed separately. See the [release audit](pre-production-audit.md) for execution results.
