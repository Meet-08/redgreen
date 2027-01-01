ALTER TABLE incidents
    ADD COLUMN first_occurred_at TIMESTAMPTZ,
    ADD COLUMN recent_logs TEXT,
    ADD COLUMN logs_fetched_at TIMESTAMPTZ,
    ADD COLUMN triage_due_at TIMESTAMPTZ,
    ADD COLUMN triage_attempts INTEGER NOT NULL DEFAULT 0;

UPDATE incidents SET first_occurred_at = last_occurred_at, triage_due_at = last_occurred_at + interval '7 seconds'
WHERE status = 'DETECTED';

CREATE INDEX idx_incidents_triage_due ON incidents (triage_due_at)
    WHERE status = 'DETECTED';
