# PulseOps

PulseOps is a multi-tenant reliability dashboard for public HTTP endpoints. It runs scheduled checks, reports availability and latency, and tracks incidents from detection to recovery.

## Run locally

Install Docker with Compose, then run the following from this directory. The PowerShell example creates a new `.env` with independent random secrets. Run the generation block once per local installation.

```powershell
function New-PulseOpsSecret {
    $bytes = New-Object byte[] 32
    $random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $random.GetBytes($bytes) } finally { $random.Dispose() }
    [Convert]::ToBase64String($bytes)
}
if (Test-Path .env) { throw ".env already exists. Keep its existing secrets." }
@(
    "DATABASE_PASSWORD=$(New-PulseOpsSecret)"
    "PULSEOPS_JWT_KEY=$(New-PulseOpsSecret)"
    "PULSEOPS_PORT=8080"
) | Set-Content -Encoding ascii .env
docker compose up --build --wait
```

On other shells, copy `.env.example` to `.env`, then fill both secret values with separately generated `openssl rand -base64 32` values before running Compose.

Open [PulseOps](http://localhost:8080), choose **Create a workspace**, and add a public health endpoint that you control. Leave the dashboard open for the automatic refresh, or select **Refresh**.

- A scheduled `HEAD` check treats HTTP 2xx as healthy. The first check normally runs within a few seconds. The next check becomes due 30 seconds after the preceding check completes.
- The first failure changes the monitor status to **Down**. A second consecutive failure opens one incident. An operator can acknowledge it, and the next successful check resolves it.
- Owners can create operator accounts in **Team** and remove monitors with their history. Operators can register monitors and acknowledge incidents.

To demonstrate the incident lifecycle, use a public endpoint under your control and switch its `HEAD` response from 200 to 503 for two checks, acknowledge the resulting incident, then restore 200.

`docker compose down` stops the stack and preserves the database volume.

## Architecture

- **Auth** issues 30-minute Spring Security bearer JWTs. BCrypt hashes passwords. The frontend holds the token in memory and asks the user to sign in again after a reload or expiry.
- **Monitoring** claims up to eight due checks per poll with PostgreSQL row locking, performs network work outside the database transaction, and commits check results, status changes, and incident transitions together. A lease prevents a stale worker from overwriting a newer attempt.
- **Incidents and dashboard** use workspace-scoped queries and composite foreign keys. A partial unique index enforces one active incident per monitor. The dashboard polls every 10 seconds and shows the latest 100 incidents with active incidents first.
- **SSRF controls** require an HTTP(S) FQDN on its scheme's default port. The probe uses a bounded DNS lookup and connects directly to one vetted public IPv4 address while preserving the hostname for HTTPS certificate verification. IPv6 connections, private and special-use IPv4 addresses, redirects, credentials, query strings, and fragments are rejected or excluded. A response deadline bounds each request.
- **Scope** includes one application process, one PostgreSQL database, and one frontend. Kafka, Redis, and AI are deferred.

The Compose gateway binds to loopback by default and applies basic login and registration rate limits. For a public deployment, provide HTTPS at the edge, configure effective client rate limits there, and restrict probe egress at the network layer, including organization-internal ranges that use public address space. Account recovery, email verification, token revocation, and configurable retention are outside this MVP. Check history persists until its monitor is removed.

## Development and tests

Use JDK 21, Maven 3.9+, and Node 22.12+.

```text
mvn -f backend/pom.xml verify
cd frontend
npm ci
npm test
npm run build
```

The Java unit suite covers the probe destination policy. To exercise Flyway and the API integration suite, set `DATABASE_TEST_URL` to a JDBC URL for a separate disposable PostgreSQL 17 database, `DATABASE_TEST_USER` to its login, and `DATABASE_TEST_PASSWORD` to its password before running Maven. The integration test uses a deterministic probe response to verify login, authorization, tenant isolation, deduplication, acknowledgement, and recovery. Maven skips that test when the JDBC URL is absent.

For hot reload, set `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD`, and `PULSEOPS_JWT_KEY` for the local backend, run `mvn -f backend/pom.xml spring-boot:run`, and start `npm run dev` from `frontend`. Vite forwards API requests to the backend on port 8080.

## API

Send the access token as `Authorization: Bearer <token>` on protected routes. Requests with a body use JSON.

| Route | Access | Request or outcome |
| --- | --- | --- |
| `POST /api/auth/register` | Public | `workspace`, `email`, `password`; creates a workspace and owner |
| `POST /api/auth/login` | Public | `workspace`, `email`, `password`; returns token, workspace and role |
| `POST /api/auth/members` | Owner | `email`, `password`; creates an operator |
| `GET /api/dashboard` | Member | Returns workspace monitors, incident history and 24-hour hourly metrics |
| `POST /api/monitors` | Member | `name`, `url`; registers a monitor |
| `DELETE /api/monitors/{id}` | Owner | Removes a monitor and its history |
| `POST /api/incidents/{id}/acknowledge` | Member | Acknowledges an active incident |
