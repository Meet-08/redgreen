-- 1. Human users (GitHub is the sole identity provider)
CREATE TABLE users
(
    id             UUID PRIMARY KEY      DEFAULT gen_random_uuid(),
    github_user_id BIGINT       NOT NULL UNIQUE, -- immutable; never key on username or email
    github_login   VARCHAR(100) NOT NULL,        -- refreshed on login; NOT unique (usernames get recycled)
    display_name   VARCHAR(200),
    email          VARCHAR(320),                 -- nullable: GitHub emails can be private
    avatar_url     TEXT,
    last_login_at  TIMESTAMPTZ,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TRIGGER trg_users_updated_at
    BEFORE UPDATE
    ON users
    FOR EACH ROW
EXECUTE FUNCTION set_updated_at();

-- 2. Revocable DB-backed sessions (skips Redis; delete row on logout)
CREATE TABLE user_sessions
(
    id         UUID PRIMARY KEY     DEFAULT gen_random_uuid(),
    user_id    UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash CHAR(64)    NOT NULL UNIQUE -- lowercase SHA-256 hex of session cookie token
        CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_user_sessions_expiry CHECK (expires_at > created_at)
);

CREATE INDEX idx_user_sessions_user_id
    ON user_sessions (user_id);

CREATE INDEX idx_user_sessions_expires_at
    ON user_sessions (expires_at);

-- 3. GitHub App installations (one active row per user/org account at a time)
CREATE TABLE github_installations
(
    id              UUID PRIMARY KEY      DEFAULT gen_random_uuid(),
    installation_id BIGINT       NOT NULL UNIQUE,
    account_id      BIGINT       NOT NULL, -- immutable GitHub user/org ID
    account_login   VARCHAR(100) NOT NULL, -- refreshed via webhook/login
    account_type    VARCHAR(20)  NOT NULL
        CHECK (account_type IN ('USER', 'ORGANIZATION')),
    status          VARCHAR(20)  NOT NULL
        CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DELETED')),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- Allows reinstall after a soft-deleted row while preventing duplicate active rows per account
CREATE UNIQUE INDEX uq_github_installations_active_account
    ON github_installations (account_id)
    WHERE status <> 'DELETED';

CREATE TRIGGER trg_github_installations_updated_at
    BEFORE UPDATE
    ON github_installations
    FOR EACH ROW
EXECUTE FUNCTION set_updated_at();

-- 4. Which logged-in users can access which GitHub App installations
-- References internal UUID github_installations(id), NOT GitHub's BIGINT installation_id
CREATE TABLE user_github_installations
(
    user_id         UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    installation_id UUID        NOT NULL REFERENCES github_installations (id) ON DELETE CASCADE,
    synced_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, installation_id)
);

CREATE INDEX idx_user_gh_installations_installation
    ON user_github_installations (installation_id);

-- 5. Link projects to the owning installation, repo ID, and creator
ALTER TABLE projects
    ADD COLUMN created_by_user_id     UUID   REFERENCES users (id) ON DELETE SET NULL,
    ADD COLUMN github_installation_id UUID   NOT NULL REFERENCES github_installations (id),
    ADD COLUMN github_repo_id         BIGINT NOT NULL UNIQUE;

CREATE INDEX idx_projects_installation
    ON projects (github_installation_id);

-- 6. Support approving a fix while logged into the dashboard (instead of only via email token)
ALTER TABLE fix_runs
    ADD COLUMN triggered_by_user_id UUID REFERENCES users (id) ON DELETE SET NULL,
    ADD CONSTRAINT chk_fix_runs_single_trigger
        CHECK (num_nonnulls(triggered_by_token_id, triggered_by_user_id) <= 1);

CREATE INDEX idx_fix_runs_triggered_by_user
    ON fix_runs (triggered_by_user_id)
    WHERE triggered_by_user_id IS NOT NULL;
