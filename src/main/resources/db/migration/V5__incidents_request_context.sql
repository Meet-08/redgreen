-- Store sanitized request context captured during error ingestion.
-- Sensitive keys (Authorization, Cookie, passwords, tokens, API keys, etc.)
-- MUST be stripped before persistence.
ALTER TABLE incidents
    ADD COLUMN request_context JSONB NOT NULL DEFAULT '{}'::jsonb
        CHECK (jsonb_typeof(request_context) = 'object');
