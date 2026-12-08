-- Evaluations of experiment runs, computed offline by the evaluator from held-out labels. They hold
-- aggregates only (metrics with intervals, paired differences, groups of identical behavior);
-- never per-record labels or losses. One evaluation per run; a validation run may be evaluated
-- again, which replaces its evaluation.
CREATE TABLE experiment_evaluation (
    run_id             UUID          PRIMARY KEY REFERENCES experiment_run (id) ON DELETE CASCADE,
    status             VARCHAR(8)    NOT NULL CHECK (status IN ('OK', 'ERROR')),
    evaluator_version  VARCHAR(32),
    labels_sha256      VARCHAR(64),
    payload            JSONB,
    error              TEXT,
    evaluated_at       TIMESTAMPTZ   NOT NULL,
    CONSTRAINT evaluation_has_payload_or_error CHECK (
        (status = 'OK' AND payload IS NOT NULL AND error IS NULL)
        OR (status = 'ERROR' AND payload IS NULL AND error IS NOT NULL))
);
