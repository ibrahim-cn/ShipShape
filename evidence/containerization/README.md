# Local container verification

Docker Engine 28.5.1 / Compose 2.40.3 on Linux ARM64 (Docker Desktop): both pinned multi-stage images built and became healthy. The repository's [verification script](../../deployment/verify-compose.py) confirmed non-root UIDs, read-only filesystems, dropped capabilities, CPU/memory/PID limits, loopback-only frontend port and no backend host port. Both the static app and the proxied API returned HTTP 200. Browser production smoke passed for website validation, Dockerfile, project, ZIP, scoring and download.

[Local measurements and self-analysis](compose-smoke.json) include one response-time sample per operation and one container stats sample. The Dockerfile rules passed; overall coverage remained incomplete because the deployment configuration alone does not supply every type of project input. These measurements establish the local configuration works, not its production capacity or egress behavior.
