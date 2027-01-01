# Incident triage and email approval

Run Mailpit with the existing Compose service and activate the Spring `dev` profile.
In IntelliJ, set **Active profiles** to `dev` in the Spring Boot run configuration
or add `--spring.profiles.active=dev` to **Program arguments** and restart.
For Gradle use `./gradlew bootRun --args='--spring.profiles.active=dev'`.
Check for `Incident triage enabled` in the startup log. Existing due incidents
are picked up automatically. Starting Compose alone does not enable the worker.
The dev profile enables the worker and sends mail to localhost port 1025.
Open [Mailpit](http://localhost:8025) to inspect messages. The dev profile still
uses the configured OpenObserve and Azure OpenAI services. Use test data.

Outside dev, set these environment variables to enable delivery.

| Variable | Example or default |
| --- | --- |
| TRIAGE_ENABLED | true |
| BACKEND_BASE_URL | https://redgreen.example.org |
| SMTP_HOST | smtp.gmail.com |
| SMTP_PORT | 587 |
| SMTP_USERNAME | Sender account |
| SMTP_PASSWORD | Provider SMTP credential |
| SMTP_FROM | Defaults to SMTP_USERNAME |
| SMTP_AUTH | true |
| SMTP_STARTTLS | true, requires STARTTLS |
| SMTP_SSL | false |

For implicit TLS use the provider's port, set SMTP_SSL to true and
SMTP_STARTTLS to false. Set FRONTEND_URL to the same origin as BACKEND_BASE_URL.
Exclude approval URLs from proxy access logs because the path contains a bearer token.

The worker polls every second for up to four concurrent incidents, starting seven
seconds after the first occurrence. V6 schedules existing DETECTED incidents using
their last known occurrence. Check the backlog before enabling outbound mail.
The worker reads up to 40 messages in a window from two minutes before the error
to five seconds after it, filtering by trace ID when valid. It scrubs common
credential patterns. Keep secrets out of source logs and stack traces.

Failed steps retry after 30 seconds. The fifth failure marks the incident FAILED.
A five-minute lease allows another worker to recover abandoned work.
SMTP acceptance and PostgreSQL commit cannot be atomic. If delivery succeeds
but commit fails, the recipient may get another email. Only committed links work.

Links expire after 24 hours. GET previews an action. POST records APPROVED or
DISMISSED and invalidates both actions through the incident state. For organization
projects, sign in as the project creator with an active installation link first.
Approval sets APPROVED. With the [worker deployment](../deploy/worker/README.md) enabled, the backend publishes a single-use grant for the approved incident and project. A preview or dismissal cannot authorize a run. Snapshot staging and worker dispatch are separate steps.

## Integration test

Use a disposable PostgreSQL 16 instance on 127.0.0.1 port 55439 with database
and user postgres and test password localcheck, and Mailpit SMTP on port 11029.
Set RG_TRIAGE_CHECK=true and run `./gradlew test --tests '*TriageTest' --rerun-tasks`.
Each run creates a fresh schema in the disposable database. The test mocks
OpenObserve and Spring AI and delivers through SMTP.
