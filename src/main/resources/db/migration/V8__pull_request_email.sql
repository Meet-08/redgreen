ALTER TABLE fix_runs
    ADD COLUMN pr_email_due_at TIMESTAMPTZ,
    ADD COLUMN pr_email_attempts INTEGER NOT NULL DEFAULT 0 CHECK (pr_email_attempts >= 0),
    ADD COLUMN pr_email_sent_at TIMESTAMPTZ;

CREATE INDEX idx_fix_runs_pr_email_due ON fix_runs (pr_email_due_at)
    WHERE pr_email_due_at IS NOT NULL;
