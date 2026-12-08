# ShipShape – AWS service selection

## 1. Status and scope

The restricted demonstration is deployed on a single EC2 host and was accepted on 2026-12-08. This document records the architecture that was actually selected. An earlier plan proposed Amplify, API Gateway, and Lambda; it was not deployed and is retained only as an alternative below.

The target is a low-traffic, reviewer-restricted demonstration with one point of failure and no availability SLA. It is not a production architecture.

## 2. Selected architecture

```mermaid
flowchart LR
  U[Approved reviewer or operator] -->|HTTPS 443| C[Caddy on EC2]
  U -->|SSH 22 from approved /32| H[Ubuntu 24.04 ARM64 host]
  C -->|loopback 4173| F[Non-root Nginx frontend]
  F -->|Docker bridge 8080| B[Spring Boot backend]
  B -->|validated public HTTP/S| P[Public websites]
  B -->|DNS to VPC resolver| D[VPC resolver]
  H --- C
  H --- F
  H --- B
```

| Layer | Selected service or component | Purpose |
|---|---|---|
| Compute | One `t4g.small` EC2 instance, `us-east-1a`, standard CPU credits | Runs both containers with predictable low-volume cost |
| Storage | One encrypted 20 GiB gp3 EBS root volume, delete on termination | Host and container images; no application database |
| Network | One VPC, public IPv4 subnet, internet gateway, default route, auto-assigned public IPv4 | IPv4-only demo path |
| Ingress | Security group with HTTP 80 for ACME/redirect, SSH and HTTPS restricted to approved `/32` sources | Port boundary in addition to host controls |
| TLS | Caddy with Let's Encrypt and DuckDNS A record | Direct HTTPS without a load balancer |
| Runtime | Docker Engine, Compose v2, two pinned ARM64 images | Non-root frontend and backend with bounded resources |
| Host firewall | nftables table `inet shipshape_guard` | Default-deny bridge egress except API, DNS, public HTTP/S, and replies |
| Provisioning | CloudFormation stack `shipshape-demo` | Ten reviewed resources with rollback tags |
| Metadata | IMDS disabled on the instance; no instance profile | Removes the instance-credential path |
| Time | Amazon Time Sync at `169.254.169.123` | Certificate and log timestamp correctness |

The frontend is published only on host loopback port 4173. Caddy is the only public TLS listener. The backend is reachable only from the frontend over the dedicated Docker bridge; its port is not published on the host.

## 3. Why EC2 Compose

The existing backend is a long-running Spring Boot application. Moving it to Lambda would require a handler/adapter, packaging changes, cold-start testing, and a different request-limit model. The project needed a reproducible demonstration, not a serverless rewrite.

A single EC2 host with Docker Compose:

- preserves the verified container images and the same runtime topology used locally;
- keeps the application and its egress controls on one reviewable host;
- avoids load balancer, NAT gateway, registry, and orchestration costs;
- makes the security boundary explicit: one public TLS listener, loopback-only frontend, no published backend, and a host nftables policy.

The trade-off is a single point of failure, manual host maintenance, and no horizontal scaling.

## 4. Security decisions

- IMDS is disabled and the instance has no IAM role. The host cannot obtain instance credentials.
- SSH and HTTPS are restricted to approved IPv4 `/32` sources. Port 80 is public only for ACME HTTP-01 and redirects.
- Caddy terminates TLS. HTTP is never served directly to the application.
- Containers run non-root, with read-only root filesystems, all capabilities dropped, `no-new-privileges`, and bounded tmpfs.
- The nftables policy is loaded before the application. It drops bridge traffic to the host and nonpublic destinations, and permits only the frontend-to-backend API, DNS to the VPC resolver, public HTTP/S, and established replies.
- Docker IPv6 is disabled. The host is IPv4-only.
- The bootstrap gate checks the pinned ED25519 host key and primary ENI MAC before Caddy and ShipShape start. It is fail-closed.
- Cloud-init is configured with `ssh_deletekeys: false` because IMDS-disabled boots fall back to `DataSourceNone`.

The security group is an additional port boundary. It does not replace the host egress policy or application URL validation.

## 5. Cost

| Item | Assumption | USD / 730 h |
|---|---|---:|
| EC2 | `t4g.small` on demand, $0.0168/hour | 12.26 |
| EBS | 20 GiB gp3 at $0.08/GiB-month | 1.60 |
| Public IPv4 | $0.005/hour | 3.65 |
| **Base estimate** | Before taxes, transfer, snapshots, monitoring, or DNS | **17.51** |

No load balancer, NAT gateway, managed database, container registry, or orchestration control plane is used. DuckDNS and Let's Encrypt do not add an AWS charge. Billing has not been reconciled against actual usage.

## 6. Alternatives considered

### Amplify Hosting + API Gateway + Lambda

The earlier plan. It would remove host administration and could scale to zero, but the existing Spring Boot application would need a Lambda-compatible integration and new cold-start, timeout, upload, and concurrency testing. API Gateway and Lambda also change the request-size and timeout model. Not selected for this demonstration.

### Amazon ECS or EKS

Both add orchestration and cost without a requirement for multiple tasks or rolling deployment. Not selected.

### AWS Fargate

A comparable 1 vCPU/2 GiB ARM task is about $28.84 for compute alone at the checked rates, before registry, routing, and logging decisions. Not selected for a single low-traffic demo.

### Amazon RDS

No persistent database is required. Not selected.

### Elastic IP or load balancer

The demo uses one auto-assigned public IPv4 and a DuckDNS record. A stable address or managed load balancer would add cost and is not required for the restricted demonstration.

## 7. Risks and limitations

- Single instance and single availability zone; no automatic failover.
- Auto-assigned public IPv4 changes after stop/start; the DuckDNS record must be updated.
- SSH and HTTPS are restricted to dynamic operator/reviewer `/32` addresses and may need updating.
- The stack is drifted because approved manual ingress changes are outside the `OperatorCidr` parameter. Full instance drift detection is blocked by the execution role's missing `ssm:ListAssociations`.
- No WAF, managed backup, centralized logging, or alerting is deployed.
- Production load, availability, and reviewer-side HTTPS were not tested.
- Teardown requires the authorized owner.

## 8. Decision and evidence

The selected architecture is one EC2 host running the verified Compose stack behind Caddy, with IMDS disabled, a fail-closed bootstrap gate, and host-level egress filtering. It is deployed and accepted as a restricted demonstration.

The live verification record is in [AWS deployment and recovery](../docs/aws-deployment.md). The final technical package contains the direct HTTPS, browser, reboot, security, egress, and CloudFormation drift evidence under `aws/live-acceptance-2026-12-08/`.
