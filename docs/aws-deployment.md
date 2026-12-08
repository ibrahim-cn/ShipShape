# AWS deployment and recovery

**Live status: `LIVE_ACCEPTANCE_PASS_WITH_LIMITATIONS` (verified 2026-12-08).** The reviewed stack is deployed as a single-host, reviewer-restricted demonstration. It is not a production service and has no availability SLA.

## Verified deployment

| Item | Observed result |
|---|---|
| Host | One `t4g.small` ARM64 instance in `us-east-1a`, Ubuntu 24.04.5 LTS, encrypted 20 GiB gp3 root volume, no instance profile |
| Release | Application revision `0a28072ae8d580a98e19da32c52c743051ef9398`; pinned ARM64 backend and frontend images |
| Direct HTTPS | `https://ship-shape.duckdns.org` served directly; valid Let's Encrypt chain (`CN=ship-shape.duckdns.org`, issuer `YE1`, valid 2026-12-08 to 2027-03-08); API health `UP`; frontend title verified; HTTP 80 returns 308 |
| Browser acceptance | Direct Chrome run passed: 94/100 provisional readiness, 20% module coverage, 64 findings, search/filter/pagination, JSON export, file and ZIP uploads, zero console errors or exceptions |
| Reboot persistence | Second controlled reboot passed: boot ID changed, host key unchanged, bootstrap gate passed, Caddy and ShipShape auto-started, containers healthy, API `UP`, HTTP 80 returned 308, IMDS remained denied |
| Metadata boundary | IMDS is disabled and applied; IPv4 metadata and IMDSv2 session issuance return HTTP 403; no instance profile |
| Network boundary | Security group allows SSH and HTTPS only from approved `/32` sources and HTTP 80 for ACME/redirect; backend is not publicly published; host nftables table `inet shipshape_guard` is active; denied bridge and documentation-range probes timed out |
| Runtime boundary | Both containers run non-root with read-only root filesystems, all capabilities dropped, and `no-new-privileges`; no upload leftovers were observed |
| Drift | Stack `shipshape-demo` is `CREATE_COMPLETE`; detection is `DRIFTED` / `DETECTION_FAILED`; `HostGroup` is `MODIFIED` for the approved manual SSH and operator-HTTPS rules; `Host` is `UNKNOWN` because the execution role lacks `ssm:ListAssociations` |
| Cost | Base estimate remains **$17.51 per 730 hours** for one `t4g.small`, 20 GiB gp3, and one public IPv4; actual billed usage has not been reconciled |

## Selected architecture and estimate

```mermaid
flowchart LR
  R[Authorized reviewer or operator] -->|HTTPS 443| C[Caddy on EC2]
  C -->|loopback 4173| N[Non-root Nginx frontend]
  N -->|Docker bridge API 8080| B[Spring Boot backend]
  B -->|Host filter then public HTTP/S only| P[Public sites]
  B -->|DNS only| D[VPC resolver]
  O[Operator SSH] -->|approved /32 only| H[Ubuntu host]
  H --- C
  H --- N
  H --- B
```

One `t4g.small` (ARM64, 2 vCPU, 2 GiB) in `us-east-1` runs the two pinned images on a dedicated IPv4-only host. Compose memory caps total 608 MiB; the remainder is reserved for Ubuntu, Docker, Caddy, and runtime overhead. Images are built on a trusted ARM64 builder and transferred as verified archives, so the demo host never runs Maven or npm.

| Item | Assumption | USD / 730 h |
|---|---|---:|
| EC2 | Linux `t4g.small` on demand, $0.0168/hour | 12.26 |
| EBS | 20 GiB gp3, $0.08/GiB-month, baseline IOPS/throughput | 1.60 |
| One public IPv4 | $0.005/hour | 3.65 |
| **Base estimate** | Before taxes, data transfer, snapshots, monitoring, or DNS/domain charges | **17.51** |

[EC2 N. Virginia public Linux rate table](https://b0.p.awsstatic.com/pricing/2.0/meteredUnitMaps/ec2/USD/current/ec2-ondemand-without-sec-sel/US%20East%20(N.%20Virginia)/Linux/index.json), [EBS](https://aws.amazon.com/ebs/pricing/), [VPC IPv4](https://aws.amazon.com/vpc/pricing/), and [Fargate](https://aws.amazon.com/fargate/pricing/) were checked 2026-12-04. No credits or Free Tier are assumed. A `t3.small` x86 host would be about $20.43 with the same storage/address. A comparable 1 vCPU/2 GiB ARM Fargate task is about $28.84 for compute alone and adds registry, routing, and logging decisions. EC2 Compose is simpler and cheaper for this demonstration. No load balancer, NAT gateway, Kubernetes, or managed database is required.

## Access, security, and release gate

The reviewed stack created one VPC, IPv4 subnet, internet gateway, default route, security group, launch template, and instance with one encrypted 20 GiB volume and one auto-assigned public IPv4. A DuckDNS A record points to the host; there is no AAAA record. An address change after stop/start requires updating the record.

SSH and HTTPS are restricted to approved IPv4 `/32` sources; port 80 is public only for ACME HTTP-01 and redirects, never the application directly. Caddy terminates HTTPS. Docker ports stay loopback-only and the backend port is not published. The operator role can read stack state but is denied security-group writes; approved ingress changes are made by the account administrator.

Disable the EC2 metadata service and verify that no IAM role is attached. Use the named IPv4 bridge wired by the [AWS Compose override](../deployment/aws/compose.aws.yml). The [host nftables policy](../deployment/aws/shipshape-egress.nft), loaded before the Compose service, drops bridge traffic to the host and nonpublic destinations. It permits only the frontend-to-backend API connection, backend DNS queries to the designated VPC resolver, public IPv4 HTTP/S, and established replies. Keep Docker IPv6 off and retain application URL validation, per-hop DNS pinning, and TLS verification. The security group is an additional port boundary, not a substitute for host address filtering.

Before opening reviewer access, confirm the correct bridge and policy are active and persist across reboot. Verify HTTPS, outbound checks against an owned public test URL, packet counters, and denied connections to an isolated test target. Confirm metadata is disabled using the approved instance configuration. Confirm the Docker bridge cannot reach host services or other private networks. Treat the release as blocked if these checks fail.

## Host-key preservation before IMDS shutdown

Disabling IMDS makes cloud-init fall back to `DataSourceNone`. On a boot with a fresh instance cache, cloud-init's default `ssh_deletekeys: true` can delete and regenerate the verified ED25519 host key, and the fail-closed bootstrap gate will then block Caddy and ShipShape. Install this drop-in **before** disabling IMDS:

```ini
# /etc/cloud/cloud.cfg.d/99-shipshape-ssh-hostkeys.cfg
# ShipShape: IMDS is intentionally disabled; cloud-init falls back to DataSourceNone.
# Never delete the admin-verified SSH host keys on subsequent boots.
ssh_deletekeys: false
```

Verify the file is root-owned, mode `0644`, and contains the setting. The account owner then disables IMDS for the exact instance in the EC2 console and confirms `HttpEndpoint=disabled` and `State=applied` through the AWS API. Only after that check, write `/etc/shipshape-bootstrap.ok` with the verified instance ID, host-key fingerprint, and primary ENI MAC. Back up any previous stamp before replacing it.

The fail-closed gate checks the pinned host key and ENI MAC before Caddy and ShipShape start. A changed host ID, failed check, or changed address requires a new review; do not copy an old stamp or host key to a replacement instance.

## Reproducible rollout

The version-controlled [deployment and recovery runbook](deployment-runbook.md) contains the operational commands. The summary below records the order and the recovery-critical checks.

1. Review the change set using the [CloudFormation template](../deployment/aws/stack.yml). Supply `AmiId` from an official Canonical Ubuntu 24.04 ARM64 EBS image with `/dev/sda1` root, the existing `KeyName`, and approved `OperatorCidr`/`ReviewerCidr`. Review stack ownership, subnets, security group, disk settings, and current price. Deploy only after explicit approval.
2. On a trusted ARM64 builder, check out the verified commit. Set `SHIPSHAPE_REVISION` to the full commit SHA, build the two images, tag them with that SHA, and save them to an archive. Record and compare SHA-256 checksums on transfer. Transfer the reviewed checkout and archive over SSH without transmitting build credentials. Install supported Docker Engine with Compose v2, nftables, and Caddy from official package repositories. Put the reviewed checkout under root-owned `/opt/shipshape` and load the images.
3. Install the cloud-init host-key drop-in from the previous section and verify it before the metadata shutdown. Then disable IMDS for the exact instance, confirm the AWS API reports `disabled`/`applied`, and write the verified bootstrap stamp.
4. Create `/etc/shipshape/release.env` containing only `SHIPSHAPE_REVISION=<verified-sha>` and `SHIPSHAPE_PORT=4173`. Validate Compose with `docker compose --env-file /etc/shipshape/release.env -f compose.yml -f deployment/aws/compose.aws.yml config --quiet`; verify bridge addressing does not overlap host routes. Check nftables with `sudo nft --check -f deployment/aws/shipshape-egress.nft`. Install the systemd units, run `sudo systemctl daemon-reload`, and start `shipshape.service`. `Requires` prevents the service from starting if the policy unit fails. Stop ShipShape before reloading or replacing its egress table; never flush unrelated host or Docker firewall rules.
5. Configure the approved DNS A record and no AAAA. Install the supplied `Caddyfile` under `/etc/caddy/Caddyfile`; set `SHIPSHAPE_DOMAIN` for Caddy via a systemd `EnvironmentFile`. Validate the config with that variable supplied before reloading Caddy. Confirm HTTP redirect, certificate issuance/renewal, loopback health, and direct HTTPS project submission. Enable the units for boot only after checks pass. Keep the previous release's image tags and configuration for rollback.

## Operations, rollback, and cleanup

- Monitor `/api/health` through HTTPS, container health, CPU credits, memory, free disk, certificate expiry, and the bootstrap gate. Keep rotated container logs (three 10 MiB files per service); cap systemd journal retention to seven days and a small disk budget. Inspect failures without logging uploads or credentials. Add billing notifications at 80% actual and 100% forecast of an approved budget (suggest $25/month; a notification does not cap spending).
- Treat the stack as drifted until reviewed. Read-only drift detection reports `HostGroup=MODIFIED` and `Host=UNKNOWN`; do not reconcile the security group or add `ssm:ListAssociations` without explicit owner approval. A future stack update could revert the approved SSH or operator-HTTPS ingress.
- Roll back by stopping `shipshape.service`, restoring the previous immutable image tags/checkout and release environment, then restarting and verifying the health and egress gates. No database or uploaded-project backup is required. Keep the release manifest and configuration in version control; export only sanitized results.
- End the demo by withdrawing the DNS record, stopping the stack and Caddy, and deleting only the approved `shipshape-demo` stack after confirming ownership. Confirm the instance and EBS volume terminated; remove any separately approved snapshots, addresses, or monitoring resources. Verify billing rather than assuming that stopping EC2 eliminates all costs.

## Evidence and limitations

The final technical package includes `aws/live-acceptance-2026-12-08/`: direct TLS/API/HTML evidence, the direct browser assertions and screenshots, post-reboot UI evidence, recovery transcripts, security and egress probes, and the CloudFormation drift JSON. The persistent checkpoint is `aws/deployment-execution-12d91ffa.json`.

Verified in AWS: stack launch, direct HTTPS, egress enforcement, IMDS denial, reboot persistence, and direct browser acceptance. Not verified: reviewer-side HTTPS from the reviewer address, an owned public Website target, production load/availability, billing reconciliation, and full drift detection for the instance resource. The operator HTTPS rule is a dynamic `/32` and may need updating if the operator address changes. Teardown remains pending owner authorization.
