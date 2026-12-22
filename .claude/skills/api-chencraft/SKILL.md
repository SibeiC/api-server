---
name: api-chencraft
description: Call the api.chencraft.com Spring Boot service. Use this whenever the user asks to hit, curl, probe, upload to, download from, issue/renew/revoke certs against, update DNS via, or otherwise invoke api.chencraft.com or dev.chencraft.com. Loads the client mTLS combined-PEM path from the MTLS_PEM env var (shell rc on macOS/Linux, Credential Manager on Windows) for /secure/** endpoints.
user-invocable: true
allowed-tools:
  - Read
  - Bash(curl *)
  - Bash(echo *)
  - Bash(printenv *)
  - Bash(env)
  - Bash(security find-generic-password *)
  - Bash(powershell *)
---

# /api-chencraft — Invoke api.chencraft.com

This skill drives HTTP calls against the chencraft Spring Boot API. It is the
canonical reference for endpoints, request shapes, and the mTLS handshake.

**Hosts**

| Env  | Base URL                    |
|------|-----------------------------|
| prod | `https://api.chencraft.com` |
| dev  | `https://dev.chencraft.com` |

OpenAPI / Swagger UI is served at `/` and `/v3/api-docs`. When in doubt,
fetch the live spec instead of guessing.

---

## Resolving the client certificate

mTLS is enforced by nginx for `/secure/**`. Public endpoints work without a
client cert. **Never hard-code, prompt for, or paste a cert path.** Always
resolve it from the environment — that is the only supported source.

The on-disk artifact is a **combined PEM** containing both the client
certificate and its private key concatenated. `curl` reads both from the
single file via `--cert`; no separate `--key` is needed.

### macOS / Linux

Expect one exported variable, set in the user's shell rc file
(`~/.zshrc`, `~/.bashrc`, or `~/.bash_profile` depending on shell):

```sh
export MTLS_PEM="$HOME/.chencraft/certs/client.pem"
```

Read it with `printenv MTLS_PEM` / `$MTLS_PEM`. If empty, **stop** and tell
the user to add the export to their shell rc and re-source it; do not invent
a path. macOS users may alternatively store the value in the login keychain
and export it at shell start — same env-var contract from the skill's
perspective.

### Windows

Expect the same variable, resolved from the user environment (set via `setx`
or System Properties → Environment Variables), or from Windows Credential
Manager under a generic credential named `MTLS_PEM`. From PowerShell:

```powershell
$pem = $env:MTLS_PEM
# Fallback to Credential Manager:
# $pem = (Get-StoredCredential -Target 'MTLS_PEM').Password
```

Same rule: if unset, ask the user to populate it. Do not guess.

### Invocation template

```sh
curl --cert "$MTLS_PEM" https://api.chencraft.com/secure/ping
```

Use `--cacert` only if the user has a private CA in play; the prod cert
chains to a public CA and does not need it.

`curl` also accepts a PKCS#12 bundle via `--cert path.p12:password
--cert-type P12` if that is what the user has on disk; the env var name
stays `MTLS_PEM` for consistency.

---

## Verifying mTLS works

Before debugging anything else, hit the dedicated probe:

```sh
curl -i --cert "$MTLS_PEM" \
     https://api.chencraft.com/secure/ping
```

- 200 + `pong` → mTLS handshake AND server-side cert lookup both passed
- 403 `Missing scope: …` → identity is fine, but this device may not call that endpoint; see Scopes
- 401 `mTLS required` → nginx didn't see a valid client cert (check paths)
- 401 `Certificate record not found` → cert presented but unknown to Mongo
- 401 `Certificate revoked` → cert is in the revoked set; issue a new one

The verification rules live in
`src/main/java/com/chencraft/common/filter/MtlsVerificationFilter.java`.
nginx sets `X-Client-Cert` / `X-Client-Verify` on the upstream request; the
filter rejects anything that didn't pass `ssl_verify_client` and (when
`app.mtls.mongo-check-mandatory=true`) cross-checks the SHA-256 fingerprint
against `CertificateRecord` in MongoDB.

---

## Scopes

The certificate proves which device is calling; scopes decide what it may do. They are stored on the
device's `CertificateRecord` in MongoDB, not in the certificate, so changing them needs no reissue.
Any device with a valid cert can `ping` and `renew`; everything else needs the scope in the endpoint
table. A denied call returns 403 `{"status":403,"message":"Missing scope: dns:write"}` and emails the
alert recipient (once per device and scope per day).

`file:read`, `file:write` (upload + delete), `github:read`, `dns:write`, `healthcheck:read`,
`healthcheck:write`, `notify:send`, `cert:admin` (onboard, revoke, assign scopes: effectively full
admin, since it can grant itself the rest).

- A new device gets exactly the scopes named in `/secure/authorize?scopes=…`; none if omitted.
- Renewal carries scopes over unchanged.
- `PUT /secure/certificate/scopes` **replaces** the whole set, so include the ones to keep.

Give a device only what it uses. On a 403, tell the user which scope is missing; do not switch to
another device's certificate.

---

## Endpoint inventory

Tag column matches the OpenAPI `tags` value. All `/secure/**` paths require
mTLS; everything else is public (but some have their own auth, noted below).

### Public

| Method | Path                       | Tag       | Notes                                                                  |
|--------|----------------------------|-----------|------------------------------------------------------------------------|
| GET    | `/healthcheck`             | healthcheck | Liveness probe; returns `text/plain` `ok`.                          |
| GET    | `/file/{filename}`         | file      | Public R2 download.                                                    |
| GET    | `/file/share?token=…`      | file      | One-time share-link download (UUID token).                             |
| GET    | `/certificate/issue?token=&deviceId=&pemFormat=` | tls | Exchanges an onboarding token for a fresh client cert.       |
| POST   | `/webhook/github/update`   | webhook   | GitHub release webhook. Requires `X-Hub-Signature-256` HMAC-SHA256 header over raw body. Body = GitHub release payload. |

### Secure (mTLS required)

| Method | Path                                        | Tag         | Scope | Body / Params                                                |
|--------|---------------------------------------------|-------------|-------|--------------------------------------------------------------|
| GET    | `/secure/ping`                              | tls         | — | —                                                            |
| GET    | `/secure/authorize`                         | tls         | `cert:admin` | Query `scopes` = comma-separated scopes for the new device. Returns short-lived `OnboardingToken { token, validUntil, scopes }`. |
| POST   | `/secure/certificate/renew`                 | tls         | — | JSON `CertificateRenewal { pemFormat? }`. **`deviceId` is server-authoritative** — derived from the verified client cert CN; any value in the body is ignored. |
| POST   | `/secure/certificate/revoke`                | tls         | `cert:admin` | JSON `CertificateRevokeRequest { mongoId?, deviceId?, fingerprintSha256?, revokeReason? }` — at least one identifier required |
| GET    | `/secure/certificate/devices`               | tls         | `cert:admin` | Lists active certs: `{ deviceId, fingerprintSha256, scopes, issuedAt, expiresAt }`. |
| PUT    | `/secure/certificate/scopes`                | tls         | `cert:admin` | JSON `DeviceScopesRequest { deviceId, scopes: [] }`. 404 if the device has no active cert. |
| GET    | `/secure/file/{filename}`                   | file        | `file:read` | Private R2 download.                                         |
| POST   | `/secure/file`                              | file        | `file:write` | `multipart/form-data`: `file` (binary) + `destination` (`PUBLIC`/`PRIVATE`/`SHARE`) |
| DELETE | `/secure/file/{filename}?namespace=…`       | file        | `file:write` | `namespace` ∈ `PUBLIC`/`PRIVATE`/`SHARE`                     |
| GET    | `/secure/github/file?repo=&path=&branch=`   | github      | `github:read` | Proxies a private GitHub repo file via server-side token.    |
| PUT    | `/secure/cloudflare/ddns`                   | cloudflare  | `dns:write` | JSON `DDNSRequest { hostname, dnsType, myIp?, proxied? }`. If `myIp` omitted, server uses caller's remote address. |
| GET    | `/secure/healthcheck/targets`               | healthcheck | `healthcheck:read` | Lists registered probe targets with latest outcome.          |
| POST   | `/secure/healthcheck/targets`               | healthcheck | `healthcheck:write` | JSON `HealthCheckTargetRequest { name, url, expectedStatus?, timeoutSeconds?, failureThresholdMinutes?, retryAttempts?, retryDelaySeconds? }` |
| DELETE | `/secure/healthcheck/targets/{id}`          | healthcheck | `healthcheck:write` | Soft-deletes a probe target.                                 |
| POST   | `/secure/notify`                            | notification | `notify:send` | JSON `NotificationRequest { subject, body, level? }` — `level` ∈ `INFO`/`WARNING`/`ERROR` (default `INFO`). Emails the fixed alert recipient (`app.alert.recipient`) via iCloud SMTP; caller cannot choose the recipient. Subject is prefixed with the caller cert CN. Returns 202 `queued` (async delivery). Limits: subject ≤200, body ≤20000 chars. |

The `/secure/` prefix is wired by
`src/main/java/com/chencraft/common/config/SecurePathConfig.java` — every
controller under package `com.chencraft.api.secure` receives it
automatically. If you add a new endpoint, update this table.

---

## Worked examples

### Issue a new client cert (public, no mTLS)

```sh
curl "https://api.chencraft.com/certificate/issue\
?token=$ONBOARDING_TOKEN&deviceId=$(hostname)&pemFormat=true"
```

### Get an onboarding token from an already-trusted device

```sh
curl --cert "$MTLS_PEM" \
     "https://api.chencraft.com/secure/authorize?scopes=notify:send"
```

### Change what a device may do

```sh
curl --cert "$MTLS_PEM" \
     -X PUT https://api.chencraft.com/secure/certificate/scopes \
     -H 'Content-Type: application/json' \
     -d '{"deviceId":"router-home","scopes":["notify:send"]}'
```

### Upload a private file

```sh
curl --cert "$MTLS_PEM" \
     -F "file=@./report.pdf" \
     -F "destination=PRIVATE" \
     https://api.chencraft.com/secure/file
```

### Update a DDNS record

```sh
curl --cert "$MTLS_PEM" \
     -X PUT https://api.chencraft.com/secure/cloudflare/ddns \
     -H 'Content-Type: application/json' \
     -d '{"hostname":"home.chencraft.com","dnsType":"A","proxied":false}'
```

### Renew the calling device's certificate

```sh
curl --cert "$MTLS_PEM" \
     -X POST https://api.chencraft.com/secure/certificate/renew \
     -H 'Content-Type: application/json' \
     -d '{"pemFormat":true}'
```

The new cert is always issued with the CN of the verified client cert presented during the
TLS handshake — you cannot specify a different deviceId. Sending one in the body is silently
ignored.

### Send a notification email

```sh
curl --cert "$MTLS_PEM" \
     -X POST https://api.chencraft.com/secure/notify \
     -H 'Content-Type: application/json' \
     -d '{"subject":"Backup finished","body":"Nightly backup completed in 42s.","level":"INFO"}'
```

Arrives as `[INFO] [<device CN>] Backup finished`, with `Sent by device: <CN>` appended to the
body. 202 means queued, not delivered — SMTP failures are only logged server-side.

### Revoke a certificate by fingerprint

```sh
curl --cert "$MTLS_PEM" \
     -X POST https://api.chencraft.com/secure/certificate/revoke \
     -H 'Content-Type: application/json' \
     -d '{"fingerprintSha256":"<64-hex>","revokeReason":"rotated"}'
```

---

## Refresh contract

This skill is the source of truth for the public surface of api.chencraft.com.
Refresh it whenever:

- A controller is added, renamed, or removed under `com.chencraft.api.*`.
- A request/response model changes shape (new required field, renamed field,
  enum value added).
- A `@RequiresScope` or the `Scope` enum changes.
- `SecurePathConfig`, `MtlsVerificationFilter`, or `SecurityConfig` changes
  what counts as protected.
- The set of supported tags in `api/models/TagConstants.java` changes.

The CLAUDE.md rule mandates a pre-commit refresh whenever changes touch any
of those files — keep this doc in lock-step with the code.
