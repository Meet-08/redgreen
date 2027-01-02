# Integrating Your Backend with RedGreen (OTLP & Error Reporting)

Connect your application to RedGreen in three steps:

1. **Create a project** in RedGreen and save your one-time **`X-RedGreen-Key`**.
2. **Export OpenTelemetry logs/traces** over OTLP/HTTP to your RedGreen OTLP URL with `X-RedGreen-Key`.
3. **Report unhandled HTTP `500` errors** to `POST /api/v1/errors` with the **same `trace_id`** and deployed **`commit_sha`**.

> RedGreen routes logs to your project's private stream automatically using `X-RedGreen-Key`. Do **not** send `Authorization`, `stream-name`, or `organization` headers to the OTLP endpoint — they are ignored/stripped at the proxy edge.

---

## 1. Prerequisites

After signing in to RedGreen and installing the GitHub App on your repository:

1. Open `/projects/new`, select your repository, enter a project name and alert email, and click create.
2. Copy the one-time **`X-RedGreen-Key`** shown after creation (you won't be able to view it again).
3. Add a [`red-green.agent.yml`](agent-yml.md) file at the root of your repository so RedGreen knows how to run your tests offline.
4. Set two environment variables in your application deployment:

```dotenv
REDGREEN_APP_URL=https://redgreens.app
REDGREEN_OTLP_URL=https://otlp.redgreens.app
REDGREEN_API_KEY=<your-X-RedGreen-Key>
GIT_COMMIT_SHA=<deployed-git-commit-sha>
```

*(Replace `redgreens.app` / `otlp.redgreens.app` with your RedGreen instance's domains if self-hosted. For local development, use `http://localhost:8080` and `http://localhost:4318`.)*

---

## 2. Export OpenTelemetry Logs (OTLP/HTTP)

RedGreen accepts standard OTLP/HTTP requests on these three paths (max body size **10 MB**):

| Signal | Endpoint |
|---|---|
| Logs | `POST <REDGREEN_OTLP_URL>/v1/logs` |
| Traces | `POST <REDGREEN_OTLP_URL>/v1/traces` |
| Metrics | `POST <REDGREEN_OTLP_URL>/v1/metrics` |

Required header on every request:

```http
X-RedGreen-Key: <your-X-RedGreen-Key>
```

### Standard OpenTelemetry SDK Environment Variables

Any OpenTelemetry SDK that supports OTLP/HTTP works out of the box with:

```dotenv
OTEL_SERVICE_NAME=my-api
OTEL_EXPORTER_OTLP_ENDPOINT=https://otlp.redgreens.app
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf
OTEL_EXPORTER_OTLP_HEADERS=X-RedGreen-Key=<your-X-RedGreen-Key>
```

> If your SDK uses `http/json` instead of `http/protobuf`, set `OTEL_EXPORTER_OTLP_PROTOCOL=http/json`. Both are accepted on `/v1/logs`, `/v1/traces`, and `/v1/metrics`.
>
> Always use **OTLP/HTTP** (not gRPC port `4317`).

### Important: Keep `trace_id` Consistent

When RedGreen triages a new incident, it queries logs matching that incident's `trace_id` across the window **`[occurred_at - 120s, occurred_at + 5s]`** (up to 40 log rows):

- Use a **lowercase hex `trace_id`** of **16–64 hex characters** (standard W3C 32-char hex trace IDs work directly).
- Emit structured log records **before** (or right when) you call `POST /api/v1/errors`, using the **exact same `trace_id`**.
- Keep your server clock synced (NTP) so log `timeUnixNano` timestamps land inside the triage window.
- If `trace_id` is omitted, RedGreen falls back to the latest logs in your project stream within the same time window.

### OpenTelemetry Collector (Optional)

If your services already export to an OpenTelemetry Collector, forward logs to RedGreen with the `otlphttp` exporter:

```yaml
exporters:
  otlphttp/redgreen:
    endpoint: https://otlp.redgreens.app
    headers:
      X-RedGreen-Key: ${env:REDGREEN_API_KEY}

service:
  pipelines:
    logs:
      receivers: [otlp]
      processors: [batch]
      exporters: [otlphttp/redgreen]
```

---

## 3. Report Unhandled Errors (`POST /api/v1/errors`)

Your global exception handler / panic hook should send a `POST` request to `<REDGREEN_APP_URL>/api/v1/errors` whenever an unhandled HTTP `500` occurs.

### Request Headers

```http
Content-Type: application/json
X-RedGreen-Key: <your-X-RedGreen-Key>
```

### Request Payload

Only **`stack_trace`** is required. Every other field is optional, though sending `trace_id` and `commit_sha` enables exact log correlation and exact-commit checkout.

```json
{
  "stack_trace": "TypeError: Cannot read properties of null (reading 'name')\n    at formatGuest (src/guest.js:4:19)",
  "environment": "production",
  "severity": "HIGH",
  "trace_id": "0123456789abcdef0123456789abcdef",
  "http_method": "GET",
  "endpoint": "/api/guest",
  "commit_sha": "02fa140cd8400d14150f2fcf5e907384dc166aac",
  "error_type": "TypeError",
  "error_message": "Cannot read properties of null (reading 'name')",
  "request_context": {
    "query": { "id": "42" },
    "headers": { "user-agent": "curl/8.5" }
  }
}
```

| Field | Required | Rules |
|---|---|---|
| `stack_trace` | **Yes** | Non-blank string, max 64,000 chars |
| `environment` | No | `^[a-z0-9][a-z0-9_-]{0,31}$` (default: `production`) |
| `severity` | No | `LOW`, `MEDIUM`, `HIGH`, or `CRITICAL` (default: `HIGH`) |
| `trace_id` | No | Max 128 chars; use 16–64 hex chars for OpenObserve `trace_id` matching |
| `http_method` | No | Uppercase HTTP verb (`GET`, `POST`, etc.), max 10 chars |
| `endpoint` | No | Request path/route, max 512 chars |
| `commit_sha` | No | Alias: `latest_commit_sha`; 7–64 hex chars (Git commit SHA running in prod) |
| `error_type` | No | Override parsed exception/error type |
| `error_message` | No | Override parsed error message |
| `request_context` | No | JSON object with request details — sensitive fields (`Authorization`, `Cookie`, passwords, tokens, keys) are automatically redacted by RedGreen |

### Response

- **`202 Accepted`** — New open incident created (triggers log fetch + triage + approval email):
  ```json
  {
    "incident_id": "91d12b94-7326-42bf-b4e7-a05c98e2f10e",
    "fingerprint": "452093dafe966a185ec204b90026e13a20c1ce6e90c3ea7c987b3941c7eb59eb",
    "is_new_incident": true,
    "occurrence_count": 1,
    "status": "DETECTED"
  }
  ```
- **`200 OK`** — Deduplicated into an existing open incident (`"is_new_incident": false`, incremented `occurrence_count`).

> **Fire-and-forget recommended:** Call `/api/v1/errors` and `/v1/logs` asynchronously with a short timeout (e.g. 2–5 seconds) so reporting failures never slow down or break your own HTTP responses.

---

## 4. Quick Smoke Test (cURL)

Verify your key, OTLP endpoint, and error endpoint before wiring up your app:

```bash
export REDGREEN_APP_URL="https://redgreens.app"
export REDGREEN_OTLP_URL="https://otlp.redgreens.app"
export REDGREEN_API_KEY="rg_..."
export TRACE_ID="$(openssl rand -hex 16)"
NOW_NS="$(date +%s)000000000"

# 1. Send an OTLP log record (expect HTTP 200)
curl -i -X POST "$REDGREEN_OTLP_URL/v1/logs" \
  -H "Content-Type: application/json" \
  -H "X-RedGreen-Key: $REDGREEN_API_KEY" \
  -d "{
    \"resourceLogs\": [{
      \"resource\": {\"attributes\": [{\"key\": \"service.name\", \"value\": {\"stringValue\": \"smoke-test\"}}]},
      \"scopeLogs\": [{
        \"logRecords\": [{
          \"timeUnixNano\": \"$NOW_NS\",
          \"severityText\": \"ERROR\",
          \"body\": {\"stringValue\": \"smoke test log for RedGreen\"},
          \"traceId\": \"$TRACE_ID\"
        }]
      }]
    }]
  }"

# 2. Report a matching error (expect HTTP 202 on first call, 200 on second)
curl -i -X POST "$REDGREEN_APP_URL/api/v1/errors" \
  -H "Content-Type: application/json" \
  -H "X-RedGreen-Key: $REDGREEN_API_KEY" \
  -d "{
    \"stack_trace\": \"Error: smoke test failure\n    at handler (src/index.js:10:5)\",
    \"environment\": \"staging\",
    \"severity\": \"HIGH\",
    \"trace_id\": \"$TRACE_ID\",
    \"http_method\": \"GET\",
    \"endpoint\": \"/smoke\"
  }"
```

*(Sending the second curl twice should return `202` with `occurrence_count: 1`, then `200` with `occurrence_count: 2` and the same `incident_id`.)*

---

## 5. Minimal Integration Examples

### Node.js (Express)

```js
import crypto from "node:crypto";

const APP_URL = process.env.REDGREEN_APP_URL;
const OTLP_URL = process.env.REDGREEN_OTLP_URL;
const API_KEY = process.env.REDGREEN_API_KEY;
const COMMIT_SHA = process.env.GIT_COMMIT_SHA;

async function emitLog(traceId, message) {
  const timeUnixNano = (BigInt(Date.now()) * 1_000_000n).toString();
  await fetch(`${OTLP_URL}/v1/logs`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-RedGreen-Key": API_KEY },
    body: JSON.stringify({
      resourceLogs: [{
        resource: { attributes: [{ key: "service.name", value: { stringValue: "my-node-api" } }] },
        scopeLogs: [{
          logRecords: [{
            timeUnixNano,
            severityText: "ERROR",
            body: { stringValue: message },
            traceId,
          }],
        }],
      }],
    }),
    signal: AbortSignal.timeout(3000),
  }).catch(() => {});
}

// Express error-handling middleware
app.use(async (err, req, res, _next) => {
  const traceId = crypto.randomBytes(16).toString("hex");
  await emitLog(traceId, `${req.method} ${req.path}: ${err.message}`);

  fetch(`${APP_URL}/api/v1/errors`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-RedGreen-Key": API_KEY },
    body: JSON.stringify({
      stack_trace: err.stack || String(err),
      environment: process.env.NODE_ENV || "production",
      severity: "HIGH",
      trace_id: traceId,
      http_method: req.method,
      endpoint: req.path,
      commit_sha: COMMIT_SHA,
      error_type: err.name,
      error_message: err.message,
    }),
    signal: AbortSignal.timeout(3000),
  }).catch(() => {});

  res.status(500).json({ error: "Internal Server Error", trace_id: traceId });
});
```

### Python (FastAPI)

```python
import os, secrets, time, traceback
import httpx
from fastapi import Request
from fastapi.responses import JSONResponse

APP_URL = os.environ["REDGREEN_APP_URL"]
OTLP_URL = os.environ["REDGREEN_OTLP_URL"]
API_KEY = os.environ["REDGREEN_API_KEY"]
COMMIT_SHA = os.environ.get("GIT_COMMIT_SHA")

@app.exception_handler(Exception)
async def handle_unhandled(request: Request, exc: Exception):
    trace_id = secrets.token_hex(16)
    now_ns = str(time.time_ns())
    headers = {"Content-Type": "application/json", "X-RedGreen-Key": API_KEY}

    async with httpx.AsyncClient(timeout=3.0) as client:
        try:
            await client.post(f"{OTLP_URL}/v1/logs", headers=headers, json={
                "resourceLogs": [{
                    "resource": {"attributes": [{"key": "service.name", "value": {"stringValue": "my-fastapi-app"}}]},
                    "scopeLogs": [{
                        "logRecords": [{
                            "timeUnixNano": now_ns,
                            "severityText": "ERROR",
                            "body": {"stringValue": f"{request.method} {request.url.path}: {exc}"},
                            "traceId": trace_id,
                        }]
                    }],
                }]
            })
            await client.post(f"{APP_URL}/api/v1/errors", headers=headers, json={
                "stack_trace": "".join(traceback.format_exception(exc)),
                "environment": "production",
                "severity": "HIGH",
                "trace_id": trace_id,
                "http_method": request.method,
                "endpoint": request.url.path,
                "commit_sha": COMMIT_SHA,
                "error_type": type(exc).__name__,
                "error_message": str(exc),
            })
        except httpx.HTTPError:
            pass

    return JSONResponse(status_code=500, content={"error": "Internal Server Error", "trace_id": trace_id})
```

### Rust (Axum)

Send the OTLP log and error report using `reqwest` with the same `trace_id` (32 lowercase hex chars):

```rust
let headers = [("X-RedGreen-Key", api_key.as_str())];

// 1. OTLP log
let _ = client
    .post(format!("{otlp_url}/v1/logs"))
    .header("X-RedGreen-Key", &api_key)
    .json(&serde_json::json!({
        "resourceLogs": [{
            "resource": { "attributes": [{ "key": "service.name", "value": { "stringValue": "my-axum-api" } }] },
            "scopeLogs": [{
                "logRecords": [{
                    "timeUnixNano": now_unix_nanos.to_string(),
                    "severityText": "ERROR",
                    "body": { "stringValue": message },
                    "traceId": trace_id,
                }]
            }]
        }]
    }))
    .send()
    .await;

// 2. Incident report (only stack_trace is required)
let _ = client
    .post(format!("{app_url}/api/v1/errors"))
    .header("X-RedGreen-Key", &api_key)
    .json(&serde_json::json!({
        "stack_trace": stack_trace,
        "environment": "production",
        "severity": "HIGH",
        "trace_id": trace_id,
        "http_method": method,
        "endpoint": path,
        "commit_sha": commit_sha,
        "error_type": "PanicError",
        "error_message": message,
    }))
    .send()
    .await;
```

### Java (Spring Boot)

For Spring Boot services, configure your OTLP log appender/exporter with:

```dotenv
OTEL_EXPORTER_OTLP_ENDPOINT=https://otlp.redgreens.app
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf
OTEL_EXPORTER_OTLP_HEADERS=X-RedGreen-Key=<your-X-RedGreen-Key>
```

And in your `@RestControllerAdvice` handler for `Exception.class`, post the formatted stack trace, current trace ID (e.g. from MDC / Micrometer `Tracer`), request method/URI, and deployed `GIT_COMMIT_SHA` to `POST <REDGREEN_APP_URL>/api/v1/errors` with header `X-RedGreen-Key`.

---

## 6. Security & Best Practices

- **Never commit `X-RedGreen-Key`** to Git — inject it from your secret manager or deployment environment.
- **Avoid logging secrets** (API keys, bearer tokens, session cookies, passwords) in OTLP log bodies.
- **Rotate compromised keys** immediately from the project settings page in RedGreen.
- **Always pass `commit_sha`** from your build/deploy pipeline (for example, Docker `--build-arg COMMIT_SHA=$(git rev-parse HEAD)`) so RedGreen checks out the exact code version that threw the error.
- **Never send `Authorization` or `stream-name`** to the OTLP URL — RedGreen's proxy strips them and assigns your stream server-side.

---

## 7. Troubleshooting

| Symptom | Cause & Fix |
|---|---|
| Opening `https://otlp.redgreens.app/` in a browser returns `404` | **Expected.** Only `POST /v1/logs`, `/v1/traces`, and `/v1/metrics` are accepted. |
| `401 Unauthorized` on `/v1/logs` or `/api/v1/errors` | Missing or invalid `X-RedGreen-Key`, or the project has been deactivated. |
| `413 Payload Too Large` on `/v1/logs` | OTLP request body exceeds the **10 MB** limit — lower your batch size. |
| `400 Bad Request` on `/api/v1/errors` | `stack_trace` is missing/blank (or > 64,000 chars), or `severity`/`environment`/`commit_sha` failed format validation. |
| Incident created, but no logs attached during triage | Verify `trace_id` matches exactly (16–64 hex chars), send logs **before or during** error reporting, and check that your host clock is accurate (triage searches `[occurred_at - 120s, occurred_at + 5s]`). |
| Incident returns `200` instead of `202` | **Expected** when the same error matches an existing open incident — `occurrence_count` is incremented and triage is not re-triggered. |
| No PR opened after approval | Confirm `red-green.agent.yml` exists at repo root, `commit_sha` is on your default branch, and your test command runs cleanly **offline**. See [`docs/agent-yml.md`](agent-yml.md). |
