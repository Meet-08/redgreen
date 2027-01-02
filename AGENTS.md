# AGENTS.md — RedGreen

Automated, backend-agnostic incident-response and PR-remediation agent. When a backend service hits an unhandled HTTP
`500`, RedGreen deduplicates the incident, pulls matching OpenTelemetry logs from OpenObserve, triages the root cause,
asks a human for approval, then runs a TDD loop in an isolated sandbox (failing test **Red** → patch **Green**) and
opens a PR on `redgreen/fix-<run_id>`. It never merges PRs, force-pushes, or modifies `.github/workflows`.

## Stack & Constraints

- **Stack:** Java 25, Spring Boot 4.2.1, Gradle (`./gradlew`), Spring Data JDBC (`ListCrudRepository` + `JdbcClient`),
  `RestClient`, Spring Security (`STATELESS`, fail-closed `UserDetailsService`), Flyway, PostgreSQL 16 (PG 13+ SQL, zero
  extensions, `gen_random_uuid()`), Spring Mail, Spring AI (Azure OpenAI Responses API + `spring-ai-agent`), Lombok.
- **Jackson (Spring Boot 4):** Use `tools.jackson.databind.ObjectMapper`; annotations remain in
  `com.fasterxml.jackson.annotation.*`.
- **Frontend:** Planned **JTE** served same-origin — do not add CORS unless a separate-origin frontend is introduced.
- **Observability & LLM:** Self-hosted OpenObserve only; LLM is strictly for triage and the Red→Green fix loop.
- **Do NOT add:** `spring-boot-starter-oauth2-client`, Redis, Kafka/RabbitMQ, Vector DB/RAG, JJWT/Nimbus, MapStruct,
  `*Impl` interfaces for single-impl services, PG `ENUM`s, or a table caching all GitHub repositories.
- **Tests:**
    - Unit/slice (no DB needed):
      `./gradlew test --tests "com.meet.redgreen.features.*" --tests "com.meet.redgreen.filter.*" --tests "com.meet.redgreen.util.*"`
    - Full suite (requires live Postgres + env vars): `./gradlew test`
- **Git & Secrets:** Public repo. Use `feat:` commit messages. Never read, print, or commit `.env`, `*.pem`, or
  `.docker-data/`; scan for secrets before pushing.

## Codebase Patterns (`com.meet.redgreen`)

- **Structure:** Keep cross-cutting code in `config/`, `error/`, `filter/`, and `util/`. Organize product code by domain
  under `features/<domain>/` (controller, service, DTOs, entities, `ListCrudRepository` + a `*JdbcRepository` when
  explicit SQL or locking is needed).
- **Errors:** Use only sealed `AppException` (`BadRequest`, `Unauthorized`, `ReauthRequired`, `Forbidden`, `NotFound`,
  `Conflict`, `Internal`). Log the cause before throwing `AppException.Internal(logMsg)`. `GlobalExceptionHandler`
  returns `{"error":"..."}` (plus `"code"` when set, e.g. `GITHUB_REAUTH_REQUIRED`) and never leaks stack traces, SQL,
  keys, or tokens.
- **Secrets in logs:** Override `toString()` to redact fields on any config or record holding credentials/tokens.
- **Browser redirects:** OAuth/setup redirect endpoints redirect back to the frontend (`/login?error=<code>`,
  `/setup/pending`, `/projects/new?installation_id=...`, `/dashboard`) rather than returning JSON errors.
- **External API pagination:** Loop pages (`per_page=100`) until empty, short page, or `total_count`, with a hard safety
  cap that throws `AppException.Internal` instead of silently truncating.

## Database & SQL Patterns

Check `src/main/resources/db/migration/` before adding a migration. Follow these patterns:

- **Schema conventions:** Attach `set_updated_at()` trigger to mutable tables; use `VARCHAR + CHECK` instead of PG
  `ENUM`; store SHA-256 hex digests as `CHAR(64) CHECK (col ~ '^[0-9a-f]{64}$')`.
- **Identifiers & FKs:** Key users on immutable external IDs (not usernames/emails). Reference internal UUID primary
  keys for foreign keys (never GitHub's `BIGINT installation_id`).
- **Concurrency & invariants in SQL:**
    - Use **partial unique indexes** for active-row invariants (open-incident dedup, single active fix run per incident,
      single non-deleted installation per account).
    - Deduplicate incidents with an upsert using `RETURNING id, (occurrence_count = 1) AS is_new_incident`.
    - Serialize concurrent writes on missing or contended rows with transaction-scoped
      `pg_advisory_xact_lock(hashtextextended(:lockKey, 0))` (and sort multi-row lock acquisitions consistently to avoid
      deadlocks).
    - Soft-delete installations (`status = 'DELETED'`) and never resurrect them; deactivate projects
      (`is_active = false`) instead of deleting incident history.
- **Spring Data JDBC / PG JDBC 42.7+ gotchas:**
    - Wrap `Instant` for `TIMESTAMPTZ` params with
      `new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, OffsetDateTime.ofInstant(val, ZoneOffset.UTC))` and read
      back as `OffsetDateTime.class` (not `java.sql.Timestamp`).
    - Wrap `BYTEA` params with `new SqlParameterValue(Types.BINARY, bytes)`.
    - `save()` with a non-null `@Id` issues `UPDATE` — use explicit `JdbcClient` `INSERT` when pre-assigning a UUID.
    - Keep encrypted token columns out of general session-loading queries (least privilege).

## Security & Auth Boundaries

Keep these five mechanisms strictly separate:

1. **App → RedGreen (`X-RedGreen-Key`):** Prefix + lowercase SHA-256 hash. Ingestion only — never for GitHub ops.
2. **Human → RedGreen (GitHub OAuth + DB sessions):** `HttpOnly; SameSite=Lax` cookie (`rg_session`, sliding renewal,
   `Origin`/`Referer` check on cookie-auth writes), Bearer fallback, PKCE + constant-time `state` check in short-lived
   callback cookie. Keep public routes in sync between `SecurityConfig` and `SessionAuthFilter`.
3. **User GitHub tokens (`ghu_` / `ghr_`):** Stored encrypted in Postgres (AES-256-GCM, random 12B IV, 128b tag,
   `version||iv||ciphertext+tag`, AAD = `session_id` UTF-8 bytes; zeroize key/IV/plaintext buffers). Serialize
   single-use `ghr_` rotation under `pg_advisory_xact_lock` + `FOR UPDATE`. Always validate GitHub OAuth `error` and
   non-blank `access_token` (HTTP `200` can carry errors). On failure, **commit** clearing stored tokens before throwing
   `AppException.ReauthRequired` (`401` JSON, never `302`).
4. **App installation tokens (`ghs_`):** Signed via PKCS#8 RSA key (fail fast on PKCS#1). Mint on demand (never cache),
   scope to a single repo with minimum permissions (`contents:write`, `pull_requests:write`; never `workflows:write`),
   pass via git `extraheader`. *Pending:* enforce non-null `githubRepoId` in `mintInstallationToken` before fix-run
   callers use it.
5. **Webhooks, CI callbacks & email approvals:** Verify `X-Hub-Signature-256` (constant-time HMAC-SHA256) on raw
   `byte[]` before parsing JSON. Planned CI callbacks and email approvals use one-time SHA-256 hashed tokens (`GET`
   confirms, `POST` consumes atomically).

**Authorization rules:**

- Always list repositories via user-scoped `GET /user/installations/{id}/repositories` using `ghu_` — never
  `/installation/repositories` or `ghs_`. Return `404` for missing/unowned (no enumeration) and `409` for suspended.
- Enforce on upcoming endpoints: re-verify user access & push permission on project creation; check project membership
  on org incident reads/approvals; clean up stale links on GitHub `403`/`404` and return `canPush` defensively.

## Planned Architecture (Not Yet Implemented)

- **OpenObserve:** Proxy validates `X-RedGreen-Key`, strips client auth/`stream-name`, injects `o2oi_` +
  `openobserve_stream` (target apps never send OTLP to Spring Boot). Read via `_search` using microsecond timestamps
  (`epoch_millis * 1000`), keep port `5080` private, set data retention before prod.
- **Error ingestion (`POST /api/v1/errors`):** Only `stack_trace` required; strip secrets (`Authorization`, `Cookie`,
  passwords/tokens) from `request_context`; compute deterministic SHA-256 `fingerprint` without waiting for LLM.
- **Fix sandbox:** Target repos define `red-green.agent.yml` (`version: 1`, `runtime`, `workspace.source_root`,
  `workspace.test_root`, `commands` with allowlisted `test`/`test_single` and optional `setup`/`build`, plus optional
  `generators`, `services`, `env`, `permissions`, `instructions`). Trusted worker runs an isolated, network-limited
  `runsc` sandbox; the backend checks out at `commit_sha` with `ghs_`, runs the Red→Green TDD loop, commits, pushes
  `redgreen/fix-<run_id>`, and opens a PR against `default_branch`. See `docs/agent-yml.md` and `docs/otlp-setup.md`.
