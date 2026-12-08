-- Batch experiment runs. A run evaluates policy configurations on records of the served split under
-- provider scenarios, with replicates for repeated stochastic trials. It stores everything needed to
-- reproduce it (record IDs, policy configurations, scenario snapshots, versions) and one result row
-- per unit (record, policy, scenario, replicate). Results hold probabilities, costs, times and the
-- providers called; never feature values or labels.

CREATE TABLE experiment_run (
    id                      UUID          PRIMARY KEY,
    name                    VARCHAR(200)  NOT NULL,
    status                  VARCHAR(16)   NOT NULL
        CHECK (status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    dataset_split           VARCHAR(16)   NOT NULL CHECK (dataset_split IN ('validation', 'test')),
    access_mode             VARCHAR(32)   NOT NULL,
    record_selection        JSONB         NOT NULL,
    record_ids              JSONB         NOT NULL,
    replicates              INTEGER       NOT NULL CHECK (replicates BETWEEN 1 AND 100),
    policies                JSONB         NOT NULL,
    scenarios               JSONB         NOT NULL,
    feature_config_version  VARCHAR(32)   NOT NULL,
    model_version           VARCHAR(128),
    reference_version       VARCHAR(128),
    code_version            VARCHAR(64)   NOT NULL,
    config_hash             VARCHAR(64)   NOT NULL,
    total_units             INTEGER       NOT NULL CHECK (total_units >= 0),
    done_units              INTEGER       NOT NULL DEFAULT 0 CHECK (done_units >= 0),
    failed_units            INTEGER       NOT NULL DEFAULT 0 CHECK (failed_units >= 0),
    cancel_requested        BOOLEAN       NOT NULL DEFAULT FALSE,
    error                   TEXT,
    created_at              TIMESTAMPTZ   NOT NULL,
    started_at              TIMESTAMPTZ,
    finished_at             TIMESTAMPTZ
);

-- At most one run is queued or running at any time.
CREATE UNIQUE INDEX experiment_run_one_active ON experiment_run ((TRUE)) WHERE status IN ('QUEUED', 'RUNNING');
CREATE INDEX experiment_run_created_idx ON experiment_run (created_at DESC);

CREATE TABLE experiment_result (
    run_id                UUID              NOT NULL REFERENCES experiment_run (id) ON DELETE CASCADE,
    policy_index          INTEGER           NOT NULL CHECK (policy_index >= 0),
    scenario_index        INTEGER           NOT NULL CHECK (scenario_index >= 0),
    record_id             VARCHAR(64)       NOT NULL,
    replicate             INTEGER           NOT NULL CHECK (replicate >= 1),
    status                VARCHAR(8)        NOT NULL CHECK (status IN ('OK', 'ERROR')),
    initial_probability   DOUBLE PRECISION  CHECK (initial_probability BETWEEN 0 AND 1),
    final_probability     DOUBLE PRECISION  CHECK (final_probability BETWEEN 0 AND 1),
    total_cost            NUMERIC(14, 4)    CHECK (total_cost >= 0),
    simulated_ms          BIGINT            CHECK (simulated_ms >= 0),
    attempts              INTEGER           CHECK (attempts >= 0),
    acquisitions          INTEGER           CHECK (acquisitions >= 0),
    failures              INTEGER           CHECK (failures >= 0),
    timeouts              INTEGER           CHECK (timeouts >= 0),
    stop_reason           VARCHAR(64),
    steps                 JSONB,
    execution_us          BIGINT            CHECK (execution_us >= 0),
    error                 TEXT,
    PRIMARY KEY (run_id, policy_index, scenario_index, record_id, replicate),
    CONSTRAINT ok_result_is_complete CHECK (status = 'ERROR' OR (final_probability IS NOT NULL
        AND initial_probability IS NOT NULL AND stop_reason IS NOT NULL AND steps IS NOT NULL)),
    CONSTRAINT error_result_has_message CHECK (status = 'OK' OR error IS NOT NULL)
);
