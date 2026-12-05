# AWS deployment preparation

**Live status: `BLOCKED_PENDING_APPROVAL`.** These files are a deployment packet; no AWS resources or account settings were changed. The target is a low-traffic, reviewer-restricted demonstration, with one point of failure and no availability SLA.

## Selected architecture and estimate

```mermaid
flowchart LR
  R[Authorized reviewer] -->|HTTPS 443| C[Caddy on EC2]
  C -->|loopback 4173| N[Non-root Nginx frontend]
  N -->|Docker bridge API 8080| B[Spring Boot backend]
  B -->|Host filter then public HTTP/S only| P[Public sites]
  B -->|DNS only| D[VPC resolver]
```

Choose **one `t4g.small`** (ARM64, 2 vCPU, 2 GiB) in `us-east-1`, with burst credits set to Standard. Run the two pinned images on a dedicated IPv4-only host. The Compose memory caps total 608 MiB; the remainder is for Ubuntu, Docker, Caddy and runtime overhead. Make images on a trusted build machine and transfer verified release archives so the demo host never runs Maven or npm. The local [container evidence](../evidence/containerization/) is a sizing input, not an AWS capacity measurement.

| Item | Assumption | USD / 730 h |
|---|---|---:|
| EC2 | Linux `t4g.small` on demand, $0.0168/hour | 12.26 |
| EBS | 20 GiB gp3, $0.08/GiB-month, baseline IOPS/throughput | 1.60 |
| One public IPv4 | $0.005/hour | 3.65 |
| **Base estimate** | Before taxes, data transfer, snapshots, monitoring, or DNS/domain charges | **17.51** |

[EC2 N. Virginia public Linux rate table](https://b0.p.awsstatic.com/pricing/2.0/meteredUnitMaps/ec2/USD/current/ec2-ondemand-without-sec-sel/US%20East%20(N.%20Virginia)/Linux/index.json), [EBS](https://aws.amazon.com/ebs/pricing/), [VPC IPv4](https://aws.amazon.com/vpc/pricing/), and [Fargate](https://aws.amazon.com/fargate/pricing/) were rechecked 2026-12-05: `t4g.small` is $0.0168/hour, gp3 storage is $0.08/GiB-month, and an in-use public IPv4 address is $0.005/hour in `us-east-1`. Reconfirm in the AWS Pricing Calculator before approval. No credits or Free Tier are assumed. Data transfer, snapshots, CloudWatch, DNS/domain charges and taxes are excluded; reviewer-demo traffic should remain below the 100 GB/month free outbound allowance, but this is not a hard cap. A `t3.small` x86 host would be about $20.43 with the same storage/address. A comparable 1 vCPU/2 GiB ARM Fargate task is about $28.84 for compute alone using the US East published rates, and adds registry, routing and logging decisions. Fargate's managed tasks are useful for scaling; EC2 Compose is simpler and cheaper for this demonstration. No load balancer, NAT gateway, Kubernetes, or managed database is required. A $25/month budget notification is recommended; it does not cap spend.

## Release image manifest

The Dockerfiles pin the build and runtime bases by digest:

| Image | Base reference |
|---|---|
| Backend build | `maven:3.9.14-eclipse-temurin-17@sha256:674de0df5a38cfe793a587829a181835f8af3ea1f556be7172e0aa547274bcc9` |
| Backend runtime | `eclipse-temurin:17-jre-noble@sha256:115348f555cbf3025f5e4815e942538d642038a74976b6236cd6130f3b039004` |
| Frontend build | `node:24-alpine@sha256:da569d43a16b0fb87cfd57abdbf55e8bf7175a19683ebca4328bbddb68061a4c` |
| Frontend runtime | `nginx:1.30-alpine-slim@sha256:e9eaa7298465eab06d618c51556fdcf3fb5061f9ff40bd28ee898fbd7ee7f900` |

The final application images are build outputs, not source constants. The prior ARM64 audit recorded backend image ID `sha256:493d375b581fef2121db7302e11e20153afdeaf5ac703e00d89e775419afba3a` and frontend image ID `sha256:20389c669ec0c6de86d77fabc92082ea9714092e7792403600bd1e4e1b01c47c`. Those IDs are historical: the backend code changed for the OSV timeout fix, and the frontend runtime performs a signed package upgrade at build time. Rebuild both images from the approved release commit on the approved ARM64 builder, tag them `shipshape/backend:<full-sha>` and `shipshape/frontend:<full-sha>`, and record:

```sh
docker image inspect --format '{{.Id}} {{.RepoDigests}}' shipshape/backend:<full-sha>
docker image inspect --format '{{.Id}} {{.RepoDigests}}' shipshape/frontend:<full-sha>
sha256sum shipshape-images.tar
```

Preflight build on the approved macOS ARM64 builder at this revision (2026-12-05) produced backend image `sha256:659a30e2e6157e491decd7651efa8a8dbef9b7a82300da06401551b2934cd770` and frontend image `sha256:a62f9f41dea232c62644de00bb352600186b14638bccd664a895426a833c7509`. The tagged release archive `shipshape-images-0a28072.tar` has SHA-256 `f68b0e3f751c623f086e8a9a737868afc64d41ed0ac8471d2fb7fee317837771`. The backend JAR inside the image hashes to `70b7f1a56417925420e146e43be9f473d58e056abfb4c835f34e22d0deac70be`; Maven output is not bit-reproducible, so the image ID, not the handover JAR hash, is the container identity. Record these values in the release manifest.

The release manifest must contain the commit SHA, both image IDs, the archive SHA-256, and the base-image table above. Do not deploy until the manifest is complete and reviewed.

## Approval and access

Approve the region, availability zone, spending limit, reviewer IPv4 CIDR, existing EC2 key pair, existing DNS zone/domain, and the release SHA. The stack pins the subnet to the approved `AvailabilityZone`; use an AZ that offers `t4g.small` (`us-east-1a`, `-b`, `-c`, `-d`, or `-f`; `us-east-1e` does not). [The stack](../deployment/aws/stack.yml) would create one VPC, IPv4 subnet, internet gateway, default route, security group, launch template and instance with one encrypted 20 GiB volume and one auto-assigned public IPv4. Add one DNS A record in the approved existing zone; an address change after stop/start requires updating it. Do not create IAM roles, Elastic IPs, Route 53 zones, alarms, or budgets as a side effect. If a stable IP or new DNS zone is needed, request separate approval.

An account-approved temporary operator role is an external launch prerequisite. Have the account owner validate its scope for CloudFormation operations on this stack, dependent EC2 networking and instance operations in `us-east-1`, read-only review, and teardown of only stack-owned resources. The packet does not grant these permissions or create a runtime instance profile. Restrict SSH and HTTPS to the approved CIDR; use key-only SSH. Port 80 serves ACME HTTP-01 and redirects, never the application directly; the approved decision is HTTP-01 with TCP 80 open to the internet for ACME and redirects only, while the application remains on 443. Caddy terminates HTTPS. Docker ports stay loopback-only; the backend port is not published.

Minimum operator scope for approval review:

- CloudFormation `CreateStack`, `UpdateStack`, `DeleteStack`, `DescribeStacks`, `DescribeStackEvents`, `DescribeStackResources` and `GetTemplate` scoped to the `shipshape-demo` stack.
- EC2 read/describe permissions in `us-east-1`; create/delete only through the reviewed stack. No `iam:*`, `route53:*`, `cloudwatch:*`, `budgets:*`, `ec2:RunInstances` outside the stack, or `ec2:CreateKeyPair`.
- One pre-existing EC2 key pair and one approved DNS A-record change in the existing hosted zone. No new IAM role, instance profile, Elastic IP, hosted zone, alarm, budget or NAT gateway.
- Temporary, MFA-backed operator sessions with a defined expiry and a named teardown owner. No long-lived access keys.

## Egress controls and release gate

Disable the EC2 metadata service in the launch template and verify that no IAM role is attached. Use the named IPv4 bridge wired by the [AWS Compose override](../deployment/aws/compose.aws.yml). The [host nftables policy](../deployment/aws/shipshape-egress.nft), loaded before the Compose service, drops bridge traffic to the host and nonpublic destinations. It permits only the frontend-to-backend API connection, the backend's DNS queries to the designated VPC resolver, public IPv4 HTTP/S, and established replies. Keep Docker IPv6 off and retain application URL validation, per-hop DNS pinning and TLS verification. The security group is an additional port boundary; it is not a substitute for host address filtering. Keep OSV off for the initial demo. The security group also permits UDP 123 to the Amazon Time Sync Service at `169.254.169.123/32`; configure `systemd-timesyncd` to use that address and verify `timedatectl` reports synchronization. Without this rule, the default Ubuntu NTP path is blocked by the security group.

Before opening reviewer access, confirm the correct bridge and policy are active and persist across reboot. On the approved instance, verify HTTPS, outbound checks against an owned public test URL, packet counters and denied connections to an isolated test target you own. Confirm metadata is disabled using the approved instance configuration. Confirm the Docker bridge cannot reach host services or other private networks. Treat the release as blocked if these checks fail; do not rely on local controls as cloud evidence.

## Controlled OSV acceptance

The default AWS Compose environment keeps OSV disabled. For the live acceptance run only, add a host-local override (do not commit it with credentials) that enables the explicit allowlist and the verified timeout:

```yaml
# /etc/shipshape/compose.acceptance-osv.yml
services:
  backend:
    environment:
      SHIPSHAPE_ADVISORIES_ENABLED: "true"
      SHIPSHAPE_ADVISORIES_PUBLIC_PACKAGES: "npm:lodash,npm:express"
      SHIPSHAPE_ADVISORIES_TIMEOUT_MS: "1500"
```

```sh
docker compose -p shipshape -f compose.yml -f deployment/aws/compose.aws.yml \
  -f /etc/shipshape/compose.acceptance-osv.yml up -d --no-build --pull never --wait --wait-timeout 75
```

Run the vulnerable, clean and forced-timeout checks from the acceptance matrix. The `SHIPSHAPE_ADVISORIES_*` environment mapping was verified locally with a 100 ms override, which produced `VULN.LOOKUP` and the deadline message. The existing egress policy already permits public HTTP/S and DNS, so no firewall change is required. After acceptance, recreate the stack with the normal `shipshape.service` configuration so OSV is disabled for the reviewer demo unless a separate approval explicitly keeps it on. The allowlist is not a substitute for review: only `npm:lodash` and `npm:express` are queried in this acceptance profile.

## Tomcat advisory recheck

Rechecked 2026-12-05: Maven Central metadata lists `11.0.29` as the latest release; `11.0.30` is not released. `CVE-2026-133325` affects `11.0.28–11.0.29` only when Tomcat clustering uses TLS 1.3 with TLS-PSK. This application does not configure Tomcat clustering or TLS-PSK, so the vulnerable path is not reachable. If clustering is ever enabled, use TLS 1.2 until `11.0.30` is available. This preserves the `CONDITIONAL GO` decision.

## Live acceptance matrix

| Area | Check | Pass criterion | Evidence to capture |
|---|---|---|---|
| Website | `https://example.com/` and `http://localhost/` | Public HTTPS returns 200 and header findings; localhost returns 400 `Host not allowed` | API JSON and browser screenshots |
| Dockerfile | Standalone synthetic Dockerfile | HTTP 200, `PASS`, eight core findings | API JSON and screenshot |
| Compose | Risky/corrected fixtures | Expected module status changes; no `ERROR` | Project JSON and screenshot |
| Secrets | Risky/corrected fixtures | `FAIL` → `PASS`; no literal secret values in output | Project JSON and export |
| Environment | Corrected fixture with applicable properties | Module evaluated or explicitly `NOT_CHECKED`; no false pass | Project JSON |
| Ignore | Risky/corrected fixtures | Expected warnings; no execution of ignored content | Project JSON |
| Spring config | Applicable corrected fixture | Module evaluated or explicitly `NOT_CHECKED` | Project JSON |
| Dependencies | Risky/corrected fixtures | `FAIL` → `PASS`; no resolved-graph overclaim | Project JSON |
| Health/reliability | Risky/corrected fixtures | `WARNING` → `PASS`; unresolved settings remain explicit | Project JSON |
| CI/CD | Risky/corrected fixtures | `FAIL` / `NOT_CHECKED`; recommendation visible | Project JSON and screenshot |
| Vulnerabilities | Live OSV: `lodash@4.17.20`, `express@5.1.0`, forced 100 ms | Four advisories; no matches; explicit `VULN.LOOKUP` on timeout | API JSON and screenshots |
| ZIP | Corrected ZIP | Same summary and module statuses as multipart | API JSON and screenshot |
| Readiness | Vulnerable and clean projects | Displayed score equals exported score; state `provisional`; coverage explicit | Browser text and JSON export |
| JSON export | Project and website exports | Schema version 1, full sanitized findings, no raw content or masked evidence | Downloaded JSON |
| Security | Reviewer CIDR, IMDSv2/disabled metadata, egress, TLS, no public app port | Only 80/443/SSH per policy; metadata unreachable; denied destinations blocked; backend not published | Command output and packet counters |
| Performance | Health, uploads, concurrency, CPU/memory/disk | No 5xx or OOM; bounded response times; instance remains responsive | Metrics/logs and timestamps |
| Reliability | Restart, reboot, certificate renewal, container health | Stack returns to `UP`; policy persists; renewal succeeds; logs retained | `systemctl`, health and Caddy output |

## Read-only preflight

Preflight on 2026-12-05 used AWS CLI `2.43.3` with profile `shipshape` in `us-east-1`. `sts get-caller-identity` returned IAM user `arn:aws:iam::390449414251:user/macShipShape` (not root). The account had no EC2 instances, CloudFormation stacks, key pairs, Elastic IPs, volumes or launch templates; the only VPC was the default `vpc-05b664d94f4436eab` (`172.31.0.0/16`). The reviewed AMI was `ami-04766a25e3caffdc1` (Ubuntu 24.04 ARM64, `/dev/sda1`, created 2026-12-03). `t4g.small` was offered in `us-east-1a/b/c/d/f`, not `us-east-1e`. `aws cloudformation validate-template` passed.

The read-only identity could not list Route 53 zones, Budgets, Cost Explorer, IAM attached policies or Pricing API data (`AccessDenied`/`AccessDeniedException`). Verify those in the console before approval; do not grant permissions automatically.

At the approval gate, run these read-only checks before any provisioning:

```sh
aws sts get-caller-identity
aws ec2 describe-instances --region us-east-1 --query 'Reservations[].Instances[].InstanceId'
aws cloudformation list-stacks --region us-east-1 --stack-status-filter CREATE_COMPLETE UPDATE_COMPLETE --query 'StackSummaries[].StackName'
aws ec2 describe-key-pairs --region us-east-1 --query 'KeyPairs[].KeyName'
aws ec2 describe-instance-type-offerings --region us-east-1 \
  --location-type availability-zone --filters 'Name=instance-type,Values=t4g.small' \
  --query 'InstanceTypeOfferings[].Location'
aws ec2 describe-images --region us-east-1 --owners 099720109477 \
  --filters 'Name=name,Values=ubuntu/images/hvm-ssd-gp3/ubuntu-noble-24.04-arm64-server-*' \
            'Name=state,Values=available' \
  --query 'Images|sort_by(@,&CreationDate)[-1].[ImageId,Name,CreationDate]'
aws cloudformation validate-template --region us-east-1 \
  --template-body file://deployment/aws/stack.yml
aws route53 list-hosted-zones --query 'HostedZones[].{Name:Name,Id:Id}'
```

Stop if the account, region, AZ, AMI, key, domain, reviewer CIDR, image IDs, archive hash or template differs from the approved plan. No `run-instances`, `create-stack`, `create-volume`, `allocate-address` or DNS mutation is part of this preparation.

## Reproducible rollout after approval

1. Review the change set using the [CloudFormation template](../deployment/aws/stack.yml). Supply `AmiId` from an official Canonical Ubuntu 24.04 ARM64 EBS image with `/dev/sda1` root, the existing `KeyName`, `OperatorCidr`, and `AvailabilityZone` (default `us-east-1a`; confirm it offers `t4g.small`). Review stack ownership, subnets, security group, disk settings and current price. Only after approval, deploy the reviewed stack in `us-east-1` using the console or `aws cloudformation deploy --region us-east-1 --stack-name shipshape-demo --template-file deployment/aws/stack.yml --parameter-overrides AmiId=<approved-ami> KeyName=<approved-key> OperatorCidr=<approved-cidr> AvailabilityZone=<approved-az>` (replace all placeholders before running).
2. On a trusted ARM64 builder, check out the verified commit. Set `SHIPSHAPE_REVISION` to the full commit SHA. Run `docker compose build`, tag `shipshape/backend:local` and `shipshape/frontend:local` with that SHA, and `docker save -o shipshape-images.tar` the two SHA tags. Record and compare its SHA-256 on transfer. Transfer the reviewed checkout and archive over SSH without transmitting build credentials. Install supported Docker Engine with Compose v2, nftables, and Caddy from official package repositories on the approved host. Put the reviewed checkout under root-owned `/opt/shipshape` and `docker load -i shipshape-images.tar`.
3. Create `/etc/shipshape/release.env` containing only `SHIPSHAPE_REVISION=<verified-sha>` and `SHIPSHAPE_PORT=4173`. Validate Compose with `docker compose --env-file /etc/shipshape/release.env -f compose.yml -f deployment/aws/compose.aws.yml config --quiet`; verify bridge addressing does not overlap host routes. Check nftables with `sudo nft --check -f deployment/aws/shipshape-egress.nft` (Ubuntu 24.04, tested with nftables 1.0.9). Install both [systemd units](../deployment/aws/) under `/etc/systemd/system`, run `sudo systemctl daemon-reload`, and start `shipshape.service`. `Requires` prevents startup if the policy unit fails. `systemctl reload shipshape-egress.service` atomically replaces the dedicated policy; validate the new file first and check counters afterwards. Never flush unrelated host or Docker firewall rules.
4. Configure the approved DNS A record. Install the supplied `Caddyfile` at `/etc/caddy/Caddyfile` and [the Caddy systemd drop-in](../deployment/aws/caddy-shipshape.conf) at `/etc/systemd/system/caddy.service.d/shipshape.conf`. In root-owned `/etc/shipshape/caddy.env`, set `SHIPSHAPE_DOMAIN` to the approved hostname (no scheme or path). Validate with `sudo -u caddy env SHIPSHAPE_DOMAIN=<approved-domain> caddy validate --config /etc/caddy/Caddyfile`. Run `systemctl daemon-reload` and restart Caddy so it reads the new environment. Confirm HTTP redirects, certificate renewal, loopback service health and HTTPS project submission. Enable the units for boot only after checks pass. Keep the previous release's image tags and configuration for rollback.

## Operations, rollback and cleanup

- Agree on monitoring and recovery before launch. The reviewer demo uses deliberate manual restart for a failed process. Monitor `/api/health` through HTTPS, container health, CPU credits, memory, free disk and time synchronization; retain rotated container logs (three 10 MiB files per service) and configure a bounded journal. Use approved billing notifications or explicitly approve manual monitoring and budget review (suggest $25/month). CloudWatch and Budgets resources are not included; notifications do not cap spending.
- Roll back by stopping `shipshape.service`, restoring the previous immutable image tags/checkout and release environment, then restarting and verifying the health and egress gates. No database or uploaded-project backup is required. Keep the release manifest and configuration in version control; export only sanitized results. If a persistent snapshot is desired, budget it explicitly.
- End the demo by stopping the stack and Caddy, removing the demo DNS record and deleting only the approved `shipshape-demo` stack after confirming ownership. Confirm the instance and EBS volume terminated; remove any separately approved snapshots, addresses, or monitoring resources. Verify billing rather than assuming that stopping EC2 eliminates all costs.

See the [pre-production audit](pre-production-audit.md) for the current offline evidence. Cloud launch, TLS issuance, network enforcement, reboot persistence, time synchronization and actual charges are hosted acceptance checks, not offline results.
