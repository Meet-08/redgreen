-- Shared trigger helper for updated_at columns
CREATE OR REPLACE FUNCTION set_updated_at()
    RETURNS TRIGGER AS
$$
BEGIN
    NEW.updated_at = NOW();
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- 1. Registered backend services (language-agnostic)
CREATE TABLE projects
(
    id                 UUID PRIMARY KEY      DEFAULT gen_random_uuid(),
    slug               VARCHAR(80)  NOT NULL UNIQUE
        CHECK (slug ~ '^[a-z0-9]+(?:-[a-z0-9]+)*$'),
    name               VARCHAR(120) NOT NULL,
    api_key_prefix     VARCHAR(16)  NOT NULL,       -- e.g. 'rg_live_a1b2' for logs
    api_key_hash       CHAR(64)     NOT NULL UNIQUE -- lowercase SHA-256 hex digest
        CHECK (api_key_hash ~ '^[0-9a-f]{64}$'),
    repo_full_name     VARCHAR(255) NOT NULL        -- 'owner/repo'
        CHECK (repo_full_name ~ '^[^/[:space:]]+/[^/[:space:]]+$'),
    default_branch     VARCHAR(120) NOT NULL DEFAULT 'main',
    alert_email        VARCHAR(255) NOT NULL,
    openobserve_stream VARCHAR(120) NOT NULL UNIQUE -- e.g. 'rg_orders_api'
        CHECK (openobserve_stream ~ '^[a-z0-9][a-z0-9_]*$'),
    is_active          BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_projects_updated_at
    BEFORE UPDATE
    ON projects
    FOR EACH ROW
EXECUTE FUNCTION set_updated_at();

-- 2. Deduplicated incidents (one active row per bug per environment)
CREATE TABLE incidents
(
    id                UUID PRIMARY KEY     DEFAULT gen_random_uuid(),
    project_id        UUID        NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    environment       VARCHAR(32) NOT NULL DEFAULT 'production',
    fingerprint       CHAR(64)    NOT NULL -- agent-computed SHA-256
        CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    status            VARCHAR(24) NOT NULL DEFAULT 'DETECTED'
        CHECK (status IN (
                          'DETECTED', 'NOTIFIED', 'APPROVED', 'FIXING',
                          'PR_OPENED', 'RESOLVED', 'DISMISSED', 'FAILED'
            )),
    severity          VARCHAR(16) NOT NULL DEFAULT 'HIGH'
        CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    trace_id          VARCHAR(128),        -- OpenObserve pointer
    error_type        VARCHAR(255),        -- agent-parsed from stack_trace
    error_message     TEXT,                -- agent-parsed from stack_trace
    stack_trace       TEXT        NOT NULL,
    http_method       VARCHAR(10),         -- optional enrichment
    endpoint          VARCHAR(512),        -- optional enrichment
    latest_commit_sha VARCHAR(64),         -- optional; fallback = branch HEAD
    suspected_file    VARCHAR(512),        -- agent-filled
    suspected_line    INTEGER CHECK (suspected_line IS NULL OR suspected_line > 0),
    llm_summary       TEXT,                -- agent-filled
    llm_root_cause    TEXT,                -- agent-filled
    occurrence_count  BIGINT      NOT NULL DEFAULT 1 CHECK (occurrence_count >= 1),
    last_occurred_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    notified_at       TIMESTAMPTZ,
    resolved_at       TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Deduplicates while open/failed; allows a fresh incident if bug regresses after RESOLVED/DISMISSED
CREATE UNIQUE INDEX uq_incidents_open_fingerprint
    ON incidents (project_id, environment, fingerprint)
    WHERE status NOT IN ('RESOLVED', 'DISMISSED');

CREATE TRIGGER trg_incidents_updated_at
    BEFORE UPDATE
    ON incidents
    FOR EACH ROW
EXECUTE FUNCTION set_updated_at();

-- 3. One-time hashed action links sent via email
CREATE TABLE approval_tokens
(
    id            UUID PRIMARY KEY      DEFAULT gen_random_uuid(),
    incident_id   UUID         NOT NULL REFERENCES incidents (id) ON DELETE CASCADE,
    token_hash    CHAR(64)     NOT NULL UNIQUE -- lowercase SHA-256 hex of URL token
        CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    action        VARCHAR(16)  NOT NULL
        CHECK (action IN ('APPROVE', 'DISMISS')),
    sent_to_email VARCHAR(255) NOT NULL,
    expires_at    TIMESTAMPTZ  NOT NULL,
    used_at       TIMESTAMPTZ,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_approval_tokens_expiry CHECK (expires_at > created_at)
);

CREATE INDEX idx_approval_tokens_incident
    ON approval_tokens (incident_id, expires_at DESC);

-- 4. Docker sandbox Red -> Green -> PR execution attempts
CREATE TABLE fix_runs
(
    id                    UUID PRIMARY KEY     DEFAULT gen_random_uuid(),
    incident_id           UUID        NOT NULL REFERENCES incidents (id) ON DELETE CASCADE,
    triggered_by_token_id UUID        REFERENCES approval_tokens (id) ON DELETE SET NULL,
    attempt_number        INTEGER     NOT NULL CHECK (attempt_number >= 1),
    status                VARCHAR(24) NOT NULL DEFAULT 'QUEUED'
        CHECK (status IN (
                          'QUEUED',
                          'RUNNING',
                          'RED_VERIFIED',
                          'GREEN_VERIFIED',
                          'PR_OPENED',
                          'FAILED',
                          'TIMED_OUT'
            )),
    base_commit_sha       VARCHAR(64) NOT NULL,
    branch_name           VARCHAR(255),
    sandbox_image         VARCHAR(255), -- Docker image tag/digest used for the run
    container_id          VARCHAR(128), -- active/last container ID for logs, kill, and cleanup
    exit_code             INTEGER,      -- container exit code (e.g. 137 = OOM/SIGKILL, 124 = timeout)
    test_file_path        VARCHAR(512),
    red_test_output       TEXT, -- proof new test failed before fix
    green_test_output     TEXT, -- proof suite passed after fix
    changed_files         JSONB       NOT NULL DEFAULT '[]'::jsonb
        CHECK (jsonb_typeof(changed_files) = 'array'),
    pr_number             INTEGER CHECK (pr_number IS NULL OR pr_number > 0),
    pr_url                VARCHAR(1024),
    pr_status             VARCHAR(16)
        CHECK (pr_status IS NULL OR pr_status IN ('OPEN', 'MERGED', 'CLOSED')),
    error_reason          TEXT,
    started_at            TIMESTAMPTZ,
    completed_at          TIMESTAMPTZ,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (incident_id, attempt_number),
    CONSTRAINT chk_fix_runs_pr_fields CHECK (
        status <> 'PR_OPENED'
            OR (
            branch_name IS NOT NULL
                AND pr_number IS NOT NULL
                AND pr_url IS NOT NULL
                AND pr_status IS NOT NULL
            )
        ),
    CONSTRAINT chk_fix_runs_time_order CHECK (
        completed_at IS NULL
            OR started_at IS NULL
            OR completed_at >= started_at
        )
);

-- Prevents two fix loops from running concurrently for the same incident
CREATE UNIQUE INDEX uq_fix_runs_single_active
    ON fix_runs (incident_id)
    WHERE status IN ('QUEUED', 'RUNNING', 'RED_VERIFIED', 'GREEN_VERIFIED');

CREATE INDEX idx_fix_runs_incident_created
    ON fix_runs (incident_id, created_at DESC);

CREATE INDEX idx_fix_runs_container_id
    ON fix_runs (container_id)
    WHERE container_id IS NOT NULL;

CREATE TRIGGER trg_fix_runs_updated_at
    BEFORE UPDATE
    ON fix_runs
    FOR EACH ROW
EXECUTE FUNCTION set_updated_at();