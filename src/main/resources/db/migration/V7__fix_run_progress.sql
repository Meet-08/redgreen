ALTER TABLE fix_runs
    ADD COLUMN phase VARCHAR(24) CHECK (phase IN (
        'CHECKOUT', 'SANDBOX', 'BASELINE', 'RED', 'REPRODUCE', 'GREEN', 'REGRESSION', 'SUITE', 'PUBLISH'
    )),
    ADD COLUMN phase_attempt INTEGER CHECK (phase_attempt BETWEEN 1 AND 3),
    ADD COLUMN baseline_exit INTEGER;
