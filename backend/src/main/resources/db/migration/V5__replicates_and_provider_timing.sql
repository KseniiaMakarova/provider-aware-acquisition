-- Replicate of the simulated provider outcomes: 0 for interactive sessions (the outcomes they had
-- before replicates existed); experiment runs use 1, 2, ... for repeated stochastic trials.
ALTER TABLE acquisition_session ADD COLUMN replicate INTEGER NOT NULL DEFAULT 0 CHECK (replicate >= 0);

-- Real time spent inside the provider call, in microseconds, kept apart from the simulated latency.
-- NULL for steps stored before it was recorded.
ALTER TABLE acquisition_step ADD COLUMN provider_execution_us BIGINT CHECK (provider_execution_us >= 0);
