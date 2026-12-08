# ShipShape AWS deployment and recovery runbook

**Status:** verified on the restricted demonstration on 2026-12-08. Use this as the version-controlled procedure; keep account-specific IDs and operator addresses in the private execution record.

## Scope and preconditions

- One `t4g.small` ARM64 Ubuntu 24.04 host in `us-east-1`, one encrypted 20 GiB gp3 root volume, one auto-assigned public IPv4, and no instance profile.
- The reviewed CloudFormation stack and release archives are approved.
- The operator has the verified ED25519 host fingerprint from the EC2 system log, not from an unauthenticated scan.
- Approved operator and reviewer IPv4 `/32` sources, an existing key pair, and an existing DNS name are recorded.
- The release SHA, image archive SHA-256, and source archive SHA-256 are recorded.
- No IAM or security-group changes are made outside the approved change set.

## 1. Build and transfer the release

On a trusted ARM64 builder at the verified commit:

```sh
REV=<full-commit-sha>
export SHIPSHAPE_REVISION="$REV"
docker compose build
docker tag shipshape/backend:local "shipshape/backend:$REV"
docker tag shipshape/frontend:local "shipshape/frontend:$REV"
docker save -o shipshape-images.tar "shipshape/backend:$REV" "shipshape/frontend:$REV"
shasum -a 256 shipshape-images.tar
```

Transfer the reviewed checkout, image archive, source archive, and bootstrap gate over SSH. Compare the image and source SHA-256 values on the host before loading. Do not transfer build credentials.

## 2. Install host packages

```sh
sudo apt-get update
sudo apt-get install -y --no-install-recommends docker.io docker-compose-v2 nftables caddy curl jq
sudo systemctl enable --now docker
sudo install -d -m 0755 /opt/shipshape
```

Extract only the reviewed Compose, egress, systemd, Caddy, and gate files under `/opt/shipshape`. Load the images and verify the platform is `linux/arm64` and the image IDs match the release manifest.

## 3. Preserve host keys before disabling IMDS

This step is mandatory. IMDS-disabled boots fall back to cloud-init `DataSourceNone`; the default `ssh_deletekeys: true` can regenerate the host key, and the fail-closed gate will block Caddy and ShipShape.

```sh
sudo tee /etc/cloud/cloud.cfg.d/99-shipshape-ssh-hostkeys.cfg >/dev/null <<'EOF'
# ShipShape: IMDS is intentionally disabled; cloud-init falls back to DataSourceNone.
# Never delete the admin-verified SSH host keys on subsequent boots.
ssh_deletekeys: false
EOF
sudo chown root:root /etc/cloud/cloud.cfg.d/99-shipshape-ssh-hostkeys.cfg
sudo chmod 0644 /etc/cloud/cloud.cfg.d/99-shipshape-ssh-hostkeys.cfg
sudo grep -qx 'ssh_deletekeys: false' /etc/cloud/cloud.cfg.d/99-shipshape-ssh-hostkeys.cfg
```

## 4. Disable IMDS and stamp the verified host

The account owner disables IMDS for the exact instance in the EC2 console. Confirm through the AWS API:

```sh
aws ec2 describe-instances --instance-ids "$INSTANCE_ID" \
  --query 'Reservations[0].Instances[0].MetadataOptions.{State:State,HttpEndpoint:HttpEndpoint,HttpTokens:HttpTokens,HttpPutResponseHopLimit:HttpPutResponseHopLimit,HttpProtocolIpv6:HttpProtocolIpv6,InstanceMetadataTags:InstanceMetadataTags}'
```

Require `HttpEndpoint=disabled`, `State=applied`, `HttpTokens=required`, no instance profile, and no user data. Confirm from the host that metadata reads and IMDSv2 session issuance are denied.

Only after that check, write the bootstrap stamp with the verified instance ID, ED25519 fingerprint, and primary ENI MAC:

```sh
printf '%s %s %s\n' "$INSTANCE_ID" "$TRUSTED_HOST_FP" "$ENI_MAC" |
  sudo tee /etc/shipshape-bootstrap.ok >/dev/null
sudo chown root:root /etc/shipshape-bootstrap.ok
sudo chmod 0644 /etc/shipshape-bootstrap.ok
sudo /usr/local/sbin/shipshape-bootstrap-gate
```

Back up any previous stamp. Do not copy a stamp or host key to a replacement instance.

## 5. Install the application, egress policy, and Caddy

```sh
cd /opt/shipshape
sudo install -d -m 0750 /etc/shipshape
printf 'SHIPSHAPE_REVISION=%s\nSHIPSHAPE_PORT=4173\n' "$REV" |
  sudo tee /etc/shipshape/release.env >/dev/null
printf 'SHIPSHAPE_DOMAIN=%s\n' "$DOMAIN" |
  sudo tee /etc/shipshape/caddy.env >/dev/null
sudo chmod 0600 /etc/shipshape/release.env /etc/shipshape/caddy.env
sudo docker compose --env-file /etc/shipshape/release.env -p shipshape \
  -f compose.yml -f deployment/aws/compose.aws.yml config --quiet
sudo nft --check -f deployment/aws/shipshape-egress.nft
```

Install the reviewed systemd units and the Caddy drop-in, run `sudo systemctl daemon-reload`, and start the egress policy before ShipShape. Validate the Caddyfile with `SHIPSHAPE_DOMAIN` supplied, then start Caddy. Confirm `inet shipshape_guard` is active and `172.30.60.0/24` does not overlap host routes.

## 6. DNS and direct HTTPS

Create the approved A record and remove any AAAA record. Confirm the public answer is the current instance address and the AAAA answer is empty. Caddy obtains the certificate through HTTP-01; port 80 must remain reachable for ACME and redirects.

Verify from an approved source:

```sh
curl -fsS "https://$DOMAIN/api/health"
curl -fsSI "http://$DOMAIN" | grep -i '^location:'
curl -fsS "https://$DOMAIN/" | grep -o '<title>[^<]*</title>'
openssl s_client -connect "$DOMAIN:443" -servername "$DOMAIN" </dev/null 2>/dev/null |
  openssl x509 -noout -subject -issuer -dates
```

Require a valid chain, the expected subject, API `UP`, the expected frontend title, and HTTP 80 returning 308. Do not bypass a certificate or host-key failure.

## 7. Verify the security boundary

```sh
sudo nft list table inet shipshape_guard
sudo ss -lntp
sudo docker ps --format '{{.Names}} {{.Status}}'
```

Require listeners on 22, 80, and 443 only; frontend on `127.0.0.1:4173`; Caddy admin on loopback; no public backend. Confirm containers are non-root, read-only, capability-dropped, and healthy. Probe the Docker bridge host address, a documentation-only address, and the metadata endpoints; require timeouts or denial. Check that nftables drop counters increase. Confirm no upload leftovers remain in the backend temporary directory.

## 8. Reboot drill

After the initial acceptance, perform a controlled reboot and verify:

1. The instance returns and strict SSH host-key verification still matches the pinned fingerprint.
2. The bootstrap gate passes.
3. Caddy, ShipShape, and egress start automatically.
4. Both containers are healthy and `/api/health` is `UP`.
5. HTTP 80 still returns 308 and direct HTTPS still works.
6. IMDS still returns HTTP 403.
7. The host key and primary ENI MAC are unchanged.

If the host key changes, stop. Do not update the pin without independent administrator confirmation. If the gate fails, use the prior stamp backup and inspect cloud-init before restarting services.

## 9. Drift and operations

Read-only drift detection is expected to report `HostGroup=MODIFIED` while approved manual ingress differs from the stack parameter. The instance resource may be `UNKNOWN` because the CloudFormation execution role lacks `ssm:ListAssociations`; do not add that permission without approval.

Monitor `/api/health`, container health, CPU credits, memory, disk, certificate expiry, and the bootstrap gate. Keep rotated container logs and bounded journal retention. Do not log uploads or credentials. Treat any unexpected security-group, IAM, or launch-template change as a release blocker.

## 10. Rollback and teardown

Rollback: stop `shipshape.service`, restore the previous immutable image tags/checkout and release environment, then restart and re-run the health, gate, and egress checks.

Teardown: withdraw the DNS record, stop the stack and Caddy, and delete only the approved `shipshape-demo` stack after confirming ownership. Confirm the instance and EBS volume terminated; remove separately approved snapshots, addresses, or monitoring resources. Verify billing rather than assuming that stopping EC2 eliminates all costs.

## Evidence to retain

- Stack events, resource IDs, template SHA-256, and change-set review.
- Host fingerprint source and pinned `known_hosts`.
- Cloud-init host-key configuration and stamp backup.
- Direct TLS/API/HTML responses and HTTP redirect.
- Browser assertions and screenshots.
- Reboot before/after boot IDs and host-key fingerprints.
- Security-group, listener, Docker runtime, nftables, and denied-probe output.
- CloudFormation drift detection and resource-drift JSON.
- Image/source archive checksums.
