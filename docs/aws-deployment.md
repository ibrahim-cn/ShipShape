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

[EC2 N. Virginia public Linux rate table](https://b0.p.awsstatic.com/pricing/2.0/meteredUnitMaps/ec2/USD/current/ec2-ondemand-without-sec-sel/US%20East%20(N.%20Virginia)/Linux/index.json), [EBS](https://aws.amazon.com/ebs/pricing/), [VPC IPv4](https://aws.amazon.com/vpc/pricing/), and [Fargate](https://aws.amazon.com/fargate/pricing/) were checked 2026-12-04. Reconfirm in the AWS Pricing Calculator before approval. No credits or Free Tier are assumed. A `t3.small` x86 host would be about $20.43 with the same storage/address. A comparable 1 vCPU/2 GiB ARM Fargate task is about $28.84 for compute alone using the US East published rates, and adds registry, routing and logging decisions. Fargate's managed tasks are useful for scaling; EC2 Compose is simpler and cheaper for this demonstration. No load balancer, NAT gateway, Kubernetes, or managed database is required.

## Approval and access

Approve the region, spending limit, reviewer IPv4 CIDR, existing EC2 key pair, existing DNS zone/domain, and the release SHA. [The stack](../deployment/aws/stack.yml) would create one VPC, IPv4 subnet, internet gateway, default route, security group, launch template and instance with one encrypted 20 GiB volume and one auto-assigned public IPv4. Add one DNS A record in the approved existing zone; an address change after stop/start requires updating it. Do not create IAM roles, Elastic IPs, Route 53 zones, alarms, or budgets as a side effect. If a stable IP or new DNS zone is needed, request separate approval.

An account-approved temporary operator role is an external launch prerequisite. Have the account owner validate its scope for CloudFormation operations on this stack, dependent EC2 networking and instance operations in `us-east-1`, read-only review, and teardown of only stack-owned resources. The packet does not grant these permissions or create a runtime instance profile. Restrict SSH and HTTPS to the approved CIDR; use key-only SSH. Port 80 serves ACME HTTP-01 and redirects, never the application directly. Caddy terminates HTTPS. Docker ports stay loopback-only; the backend port is not published.

## Egress controls and release gate

Disable the EC2 metadata service in the launch template and verify that no IAM role is attached. Use the named IPv4 bridge wired by the [AWS Compose override](../deployment/aws/compose.aws.yml). The [host nftables policy](../deployment/aws/shipshape-egress.nft), loaded before the Compose service, drops bridge traffic to the host and nonpublic destinations. It permits only the frontend-to-backend API connection, the backend's DNS queries to the designated VPC resolver, public IPv4 HTTP/S, and established replies. Keep Docker IPv6 off and retain application URL validation, per-hop DNS pinning and TLS verification. The security group is an additional port boundary; it is not a substitute for host address filtering. Keep OSV off for the initial demo.

Before opening reviewer access, confirm the correct bridge and policy are active and persist across reboot. On the approved instance, verify HTTPS, outbound checks against an owned public test URL, packet counters and denied connections to an isolated test target you own. Confirm metadata is disabled using the approved instance configuration. Confirm the Docker bridge cannot reach host services or other private networks. Treat the release as blocked if these checks fail; do not rely on local controls as cloud evidence.

## Reproducible rollout after approval

1. Review the change set using the [CloudFormation template](../deployment/aws/stack.yml). Supply `AmiId` from an official Canonical Ubuntu 24.04 ARM64 EBS image with `/dev/sda1` root, the existing `KeyName`, and `OperatorCidr`. Review stack ownership, subnets, security group, disk settings and current price. Only after approval, deploy the reviewed stack in `us-east-1` using the console or `aws cloudformation deploy --region us-east-1 --stack-name shipshape-demo --template-file deployment/aws/stack.yml --parameter-overrides AmiId=<approved-ami> KeyName=<approved-key> OperatorCidr=<approved-cidr>` (replace all placeholders before running).
2. On a trusted ARM64 builder, check out the verified commit. Set `SHIPSHAPE_REVISION` to the full commit SHA. Run `docker compose build`, tag `shipshape/backend:local` and `shipshape/frontend:local` with that SHA, and `docker save -o shipshape-images.tar` the two SHA tags. Record and compare its SHA-256 on transfer. Transfer the reviewed checkout and archive over SSH without transmitting build credentials. Install supported Docker Engine with Compose v2, nftables, and Caddy from official package repositories on the approved host. Put the reviewed checkout under root-owned `/opt/shipshape` and `docker load -i shipshape-images.tar`.
3. Create `/etc/shipshape/release.env` containing only `SHIPSHAPE_REVISION=<verified-sha>` and `SHIPSHAPE_PORT=4173`. Validate Compose with `docker compose --env-file /etc/shipshape/release.env -f compose.yml -f deployment/aws/compose.aws.yml config --quiet`; verify bridge addressing does not overlap host routes. Check nftables with `sudo nft --check -f deployment/aws/shipshape-egress.nft` (Ubuntu 24.04, tested with nftables 1.0.9). Install both [systemd units](../deployment/aws/) under `/etc/systemd/system`, run `sudo systemctl daemon-reload`, and start `shipshape.service`. `Requires` prevents startup if the policy unit fails. `systemctl reload shipshape-egress.service` atomically replaces the dedicated policy; validate the new file first and check counters afterwards. Never flush unrelated host or Docker firewall rules.
4. Configure the approved DNS A record. Install the supplied `Caddyfile` at `/etc/caddy/Caddyfile` and [the Caddy systemd drop-in](../deployment/aws/caddy-shipshape.conf) at `/etc/systemd/system/caddy.service.d/shipshape.conf`. In root-owned `/etc/shipshape/caddy.env`, set `SHIPSHAPE_DOMAIN` to the approved hostname (no scheme or path). Validate with `sudo -u caddy env SHIPSHAPE_DOMAIN=<approved-domain> caddy validate --config /etc/caddy/Caddyfile`. Run `systemctl daemon-reload` and restart Caddy so it reads the new environment. Confirm HTTP redirects, certificate renewal, loopback service health and HTTPS project submission. Enable the units for boot only after checks pass. Keep the previous release's image tags and configuration for rollback.

## Operations, rollback and cleanup

- Agree on monitoring and recovery before launch. The reviewer demo uses deliberate manual restart for a failed process. Monitor `/api/health` through HTTPS, container health, CPU credits, memory, free disk and time synchronization; retain rotated container logs (three 10 MiB files per service) and configure a bounded journal. Use approved billing notifications or explicitly approve manual monitoring and budget review (suggest $25/month). CloudWatch and Budgets resources are not included; notifications do not cap spending.
- Roll back by stopping `shipshape.service`, restoring the previous immutable image tags/checkout and release environment, then restarting and verifying the health and egress gates. No database or uploaded-project backup is required. Keep the release manifest and configuration in version control; export only sanitized results. If a persistent snapshot is desired, budget it explicitly.
- End the demo by stopping the stack and Caddy, removing the demo DNS record and deleting only the approved `shipshape-demo` stack after confirming ownership. Confirm the instance and EBS volume terminated; remove any separately approved snapshots, addresses, or monitoring resources. Verify billing rather than assuming that stopping EC2 eliminates all costs.

See the [pre-production audit](pre-production-audit.md) for the current offline evidence. Cloud launch, TLS issuance, network enforcement, reboot persistence, time synchronization and actual charges are hosted acceptance checks, not offline results.
