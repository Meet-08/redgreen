-- Monotonic counter incremented whenever repositories are removed from an installation.
-- Lets ProjectService detect concurrent installation_repositories.removed webhooks
-- without holding a DB lock across external GitHub API calls or caching repository rows.
ALTER TABLE github_installations
    ADD COLUMN repo_removal_version BIGINT NOT NULL DEFAULT 0 CHECK (repo_removal_version >= 0);
