-- Encrypted per-session GitHub user-to-server tokens (ghu_ / ghr_).
-- Encrypted with AES-256-GCM (APP_TOKEN_ENCRYPTION_KEY), 12B random IV, 128b tag,
-- wire format: version(1B) || iv(12B) || ciphertext+tag, AAD = session_id UTF-8 bytes.
-- Cleared automatically on logout (row deletion) or on refresh failure / invalid token.
ALTER TABLE user_sessions
    ADD COLUMN github_access_token_enc         BYTEA,
    ADD COLUMN github_access_token_expires_at  TIMESTAMPTZ,
    ADD COLUMN github_refresh_token_enc        BYTEA,
    ADD COLUMN github_refresh_token_expires_at TIMESTAMPTZ;
