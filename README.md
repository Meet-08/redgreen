# RedGreen

**Automated, backend-agnostic incident response and PR remediation.**

When a monitored backend service hits an unhandled HTTP `500`, RedGreen deduplicates the incident, pulls correlated OpenTelemetry logs from OpenObserve, triages the root cause with an LLM, asks a human for approval, and runs a **Red → Green TDD loop** inside an isolated gVisor sandbox before opening a pull request.

RedGreen **never** merges PRs, force-pushes, or modifies `.github/workflows`.

---

## How It Works

```mermaid
flowchart LR
    App["Your App"]
    Caddy["Caddy OTLP Proxy"]
    O2["OpenObserve (:5080 private)"]
    Backend["RedGreen Backend"]
    PG["PostgreSQL 16"]
    Human["Human (Email / JTE UI)"]
    Worker["Isolated Worker (rgworker + runsc)"]
    GH["GitHub (PR)"]

    App -->|"POST /v1/logs, traces, metrics"| Caddy
    Caddy -->|"Inject o2oi_ + stream"| O2
    Caddy -.->|"GET /internal/otlp/resolve"| Backend
    App -->|"POST /api/v1/errors"| Backend
    Backend <--> PG
    Backend -->|"Query logs by trace_id"| O2
    Backend -->|"One-time approval link"| Human
    Backend -->|"Unix socket + grant file"| Worker
    Backend -->|"Open PR (redgreen/fix-run)"| GH
```

1. **Ingest & Deduplicate** — `POST /api/v1/errors` stores the sanitized error, computes a deterministic SHA-256 fingerprint, and groups repeat occurrences into a single open incident.
2. **Correlate Logs** — Fetches OpenTelemetry logs from your project's private OpenObserve stream matching the incident's `trace_id`.
3. **Triage & Request Approval** — Analyzes the stack trace and logs via Azure OpenAI (Responses API) and emails the project alert address with one-time **Approve** / **Dismiss** links.
4. **Verify Red → Green in Isolation** — After human confirmation, a separate unprivileged worker checks out the exact `commit_sha` and runs your `red-green.agent.yml` test command offline under gVisor (`runsc`):
   - **Baseline** — records the current test suite exit code.
   - **Red** — writes a new regression test under `test_root` and verifies it reproduces the failure.
   - **Green** — patches one source file under `source_root`, confirms the regression test passes, then verifies the full test suite passes.
5. **Open Pull Request** — Commits only the new test and patched source file to `redgreen/fix-<run_id>`, opens a PR against `default_branch`, and sends an outcome email.

---

## Security & Isolation Guarantees

| Boundary | Enforcement |
|---|---|
| **App ingestion (`X-RedGreen-Key`)** | Prefix + SHA-256 hash in PostgreSQL. Scoped strictly to error ingestion and OTLP stream routing — never usable for GitHub operations. |
| **Human access** | GitHub OAuth + database-backed `HttpOnly; SameSite=Lax` sessions (`rg_session`) with PKCE, `Origin`/`Referer` checks on writes, and encrypted user tokens (AES-256-GCM). |
| **GitHub App tokens (`ghs_`)** | Signed with a PKCS#8 RSA key and minted on demand per repository with minimum permissions (`contents:write`, `pull_requests:write`). Never cached. |
| **Observability** | OpenObserve stays on a private network (`:5080`). Caddy strips client auth/routing headers and injects `o2oi_` + `stream-name`; triage search uses a separate read-only account. |
| **Approval links** | One-time SHA-256-hashed tokens — `GET` renders a confirmation page, `POST` consumes atomically. |
| **Sandbox worker** | Dedicated Linux account (`rgworker`) running rootless Docker + gVisor (`runsc`), `--pull=never`, `--cap-drop=ALL`, internal isolated network, and `nftables` UID egress blocking. Zero access to DB, GitHub, LLM, or SMTP credentials. |

---

## Documentation

| Guide | Who It's For | What It Covers |
|---|---|---|
| [`docs/otlp-setup.md`](docs/otlp-setup.md) | App teams integrating with RedGreen | Sending OTLP logs/traces/metrics (`X-RedGreen-Key`), OpenTelemetry SDK/Collector setup, `POST /api/v1/errors`, and Node.js / Python / Rust / Java examples |
| [`docs/agent-yml.md`](docs/agent-yml.md) | Repo owners enabling auto-fixes | `red-green.agent.yml` schema, 29 built-in runtimes, allowlisted commands, 6 sidecar services, secret generators, and language templates |
| [`deploy/worker/README.md`](deploy/worker/README.md) | Operators deploying EC2 | Provisioning `rgworker`, rootless Docker, gVisor (`runsc`), `nftables`, `workerDist`, and `redgreen-worker@serve.service` |

---

## Connect Your Application

1. Sign in to RedGreen and install the GitHub App on your repository.
2. Create a project at `/projects/new` and save the one-time **`X-RedGreen-Key`**.
3. Add a [`red-green.agent.yml`](docs/agent-yml.md) file at the root of your repository.
4. Configure OpenTelemetry OTLP/HTTP export and report unhandled `500` errors following [`docs/otlp-setup.md`](docs/otlp-setup.md).

---

## Self-Hosting RedGreen

### Tech Stack

Java 25 · Spring Boot 4.2.1 · Gradle · Spring Data JDBC (`ListCrudRepository` + `JdbcClient`) · Spring Security (`STATELESS`) · Flyway · PostgreSQL 16+ · Spring Mail · Spring AI (Azure OpenAI Responses API) · JTE (same-origin UI) · OpenObserve `v1.3.0` · Caddy 2 · Rootless Docker + gVisor (`runsc`)

### Local Development

**Prerequisites:** Java 25 JDK, Docker & Docker Compose, a GitHub App (PKCS#8 RSA private key), and an Azure OpenAI deployment supporting the Responses API.

1. Copy [`deploy/.env.example`](deploy/.env.example) to `.env` at the repo root and configure:
   - **Database:** `DATABASE_URL`, `DATABASE_NAME`, `DATABASE_USER`, `DATABASE_PASSWORD`
   - **Auth & security:** `APP_TOKEN_ENCRYPTION_KEY` (`openssl rand -base64 32`), `BACKEND_BASE_URL=http://localhost:8080`, `APP_COOKIE_SECURE=false`
   - **GitHub App:** `GITHUB_APP_ID`, `GITHUB_APP_SLUG`, `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`, `GITHUB_WEBHOOK_SECRET`, and `GITHUB_APP_PRIVATE_KEY_PATH` or `GITHUB_APP_PRIVATE_KEY_BASE64`
   - **Azure OpenAI:** `AZURE_OPENAI_BASE_URL`, `AZURE_OPENAI_API_KEY`, `AZURE_OPENAI_MODEL`, `SPRING_AI_OPENAI_RESPONSES_MODEL` (same deployment name)
   - **OpenObserve & OTLP proxy:** `OPENOBSERVE_ORG`, `OPENOBSERVE_ADMIN_EMAIL`, `OPENOBSERVE_ADMIN_PASSWORD`, `OPENOBSERVE_INGEST_AUTH_BASIC` (raw Base64 of `<token_name>:<o2oi_token>`, no `Basic ` prefix), `OPENOBSERVE_SEARCH_USER`, `OPENOBSERVE_SEARCH_PASSWORD`, `OTLP_PROXY_SHARED_SECRET` (`openssl rand -hex 32`)
   - **Triage & Mailpit SMTP:** `TRIAGE_ENABLED=true`, `SMTP_HOST=localhost`, `SMTP_PORT=1025`, `SMTP_AUTH=false`, `SMTP_STARTTLS=false`, `SMTP_FROM=redgreen@example.com`

2. Start backing services (PostgreSQL, Mailpit on `:8025`/`:1025`, OpenObserve on `127.0.0.1:5080`, Caddy OTLP proxy on `:4318`):

   ```bash
   docker compose up -d
   ```

3. Run the backend (Flyway migrations run automatically on startup):

   ```bash
   ./gradlew bootRun
   ```

   *(On Windows: `.\gradlew.bat bootRun`.)*

### Production Deployment (EC2)

Use [`deploy/compose.prod.yml`](deploy/compose.prod.yml) with an external PostgreSQL 16+ database and DNS `A` records for `APP_DOMAIN` and `OTLP_DOMAIN`.

1. **Build the backend image** (`compose.prod.yml` references `${BACKEND_IMAGE}` without a `build:` section):

   ```bash
   docker build -t redgreen:prod .
   ```

2. **Start the stack:**

   ```bash
   # Web app + OTLP proxy + OpenObserve
   docker compose --env-file .env -f deploy/compose.prod.yml up -d

   # With the single-host sandbox worker (after following deploy/worker/README.md)
   docker compose --env-file .env \
     -f deploy/compose.prod.yml \
     -f deploy/compose.worker.yml \
     up -d
   ```

   When `compose.worker.yml` is enabled, also set:
   - `RG_PUBLISH_GID` — numeric GID of `rgpublish` (`getent group rgpublish | cut -d: -f3`)
   - `GIT_COMMIT_EMAIL` — commit author/committer email for PR branches (`GIT_COMMIT_NAME` defaults to `RedGreen`)

3. **Apply `.env` or image updates:**

   ```bash
   docker compose --env-file .env \
     -f deploy/compose.prod.yml \
     -f deploy/compose.worker.yml \
     up -d --force-recreate backend
   ```

4. **Configure your GitHub App URLs** (replace `redgreens.app` with your `APP_DOMAIN`):

   | Setting | Value |
   |---|---|
   | Homepage URL | `https://redgreens.app` |
   | OAuth Callback URL | `https://redgreens.app/api/v1/auth/github/callback` |
   | Setup URL | `https://redgreens.app/api/v1/github/setup` |
   | Webhook URL | `https://redgreens.app/webhooks/github` |

---

## Testing

```bash
# Unit & slice tests (no database required)
./gradlew test \
  --tests "com.meet.redgreen.features.*" \
  --tests "com.meet.redgreen.filter.*" \
  --tests "com.meet.redgreen.util.*"

# Full suite (requires live PostgreSQL + environment variables)
./gradlew test
```

---

## Repository Layout

```text
src/main/java/com/meet/redgreen/
├── config/                  # Spring Security, RestClient, OpenObserve & app properties
├── error/                   # Sealed AppException + GlobalExceptionHandler
├── filter/                  # SessionAuthFilter (cookie / Bearer auth)
├── util/                    # Crypto, hashing & sanitization helpers
└── features/
    ├── auth/                # GitHub OAuth + DB sessions
    ├── projects/            # Project setup & X-RedGreen-Key management
    ├── github/              # GitHub App JWT/installation tokens, setup & webhooks
    ├── openobserve/         # /internal/otlp/resolve + OpenObserve _search client
    ├── incidents/           # POST /api/v1/errors, dedup, sanitization & incident UI/API
    ├── triage/              # Scheduled triage worker, approval emails & one-time tokens
    ├── fix/                 # FixDispatcher, FixLoop (Red → Green) & FixGit PR publishing
    ├── sandbox/             # red-green.agent.yml parser, catalogs, DockerSandbox & WorkerMain
    └── ui/                  # Same-origin JTE controllers & themes

deploy/
├── compose.prod.yml         # Production Caddy + backend + OpenObserve
├── compose.worker.yml       # Single-host worker socket & approvals bind mounts
├── Caddyfile                # Production HTTPS + OTLP proxy config
├── Caddyfile.local          # Local OTLP proxy config (:4318)
├── .env.example             # Environment variable template
└── worker/                  # install.sh, systemd units, nftables rules, daemon.json & README
```

---

## Contributing

- Keep code changes domain-scoped under `features/<domain>/` and follow the patterns in [`AGENTS.md`](AGENTS.md).
- Never commit `.env`, `*.pem`, or `.docker-data/`.
- Use `feat:` commit messages and run the unit/slice test suite before opening a PR.
