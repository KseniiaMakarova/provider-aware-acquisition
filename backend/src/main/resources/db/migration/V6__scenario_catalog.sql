-- Provider scenario catalog. Until now the scenarios were JSON files read at startup; from now on
-- all scenarios, the original four included, live here. Sessions keep their own snapshot of the
-- scenario they ran with, so the catalog never changes how a stored session is read.
--
-- Scenarios are immutable: settings are never updated, rows are never deleted. Presets cannot be
-- archived; a custom scenario can be archived once, which removes it from selection only.

CREATE TABLE provider_scenario (
    id            VARCHAR(64)  PRIMARY KEY CHECK (id ~ '^[a-z0-9][a-z0-9-]*$'),
    display_name  VARCHAR(100) NOT NULL CHECK (length(btrim(display_name)) > 0),
    description   TEXT,
    kind          VARCHAR(16)  NOT NULL CHECK (kind IN ('PRESET', 'CUSTOM')),
    seed          BIGINT       NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    archived_at   TIMESTAMPTZ,
    CONSTRAINT presets_are_never_archived CHECK (kind = 'CUSTOM' OR archived_at IS NULL)
);

CREATE TABLE provider_scenario_setting (
    scenario_id        VARCHAR(64)       NOT NULL REFERENCES provider_scenario (id),
    provider_id        VARCHAR(64)       NOT NULL,
    cost               NUMERIC(14, 4)    NOT NULL CHECK (cost >= 0 AND cost <= 1000000),
    latency_ms         BIGINT            NOT NULL CHECK (latency_ms >= 0 AND latency_ms <= 3600000),
    latency_jitter_ms  BIGINT            NOT NULL DEFAULT 0 CHECK (latency_jitter_ms >= 0 AND latency_jitter_ms <= 600000),
    timeout_ms         BIGINT            CHECK (timeout_ms IS NULL OR (timeout_ms > 0 AND timeout_ms <= 3600000)),
    failure_rate       DOUBLE PRECISION  NOT NULL CHECK (failure_rate >= 0 AND failure_rate <= 1),
    available          BOOLEAN           NOT NULL,
    PRIMARY KEY (scenario_id, provider_id)
);

CREATE FUNCTION provider_scenario_guard() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Provider scenario % cannot be deleted; archive a custom scenario instead', OLD.id;
    END IF;
    IF NEW.id <> OLD.id OR NEW.display_name <> OLD.display_name
        OR NEW.description IS DISTINCT FROM OLD.description OR NEW.kind <> OLD.kind OR NEW.seed <> OLD.seed
        OR NEW.created_at <> OLD.created_at OR OLD.archived_at IS NOT NULL OR NEW.archived_at IS NULL THEN
        RAISE EXCEPTION 'Provider scenario % is immutable; a custom scenario can only be archived, once', OLD.id;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER provider_scenario_immutable
    BEFORE UPDATE OR DELETE ON provider_scenario
    FOR EACH ROW EXECUTE FUNCTION provider_scenario_guard();

CREATE FUNCTION provider_scenario_setting_guard() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'Provider scenario settings are immutable (scenario %)', OLD.scenario_id;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER provider_scenario_setting_immutable
    BEFORE UPDATE OR DELETE ON provider_scenario_setting
    FOR EACH ROW EXECUTE FUNCTION provider_scenario_setting_guard();

-- The four original scenarios, with the IDs, descriptions, seeds and values of the Phase 3 files
-- (now kept in config/archive/scenarios-v1/). Only the display names are new. The creation time
-- is when they were introduced.
INSERT INTO provider_scenario (id, display_name, description, kind, seed, created_at) VALUES
    ('default-v1', 'Neutral providers',
     'Neutral baseline: every provider has the same cost and latency, is available and never fails. Costs are experimental units, not money.',
     'PRESET', 42, '2026-11-22 21:54:42+00'),
    ('costly-repayment-v1', 'Expensive Repayment History',
     'Repayment History is expensive (cost 10); the other providers are as in default-v1. Demonstration scenario, not calibrated.',
     'PRESET', 42, '2026-11-22 21:54:42+00'),
    ('repayment-unavailable-v1', 'Repayment History unavailable',
     'Repayment History is unavailable; the other providers are as in default-v1. Demonstration scenario, not calibrated.',
     'PRESET', 42, '2026-11-22 21:54:42+00'),
    ('unreliable-v1', 'Unreliable providers',
     'Unreliable providers: Repayment History is slow (600-1400 ms, timeout 1000 ms) and fails 10% of the time; Billing History fails 30% of the time; Payment History takes 300-700 ms with a 600 ms timeout. Demonstration scenario, not calibrated.',
     'PRESET', 42, '2026-11-22 21:54:42+00');

INSERT INTO provider_scenario_setting
    (scenario_id, provider_id, cost, latency_ms, latency_jitter_ms, timeout_ms, failure_rate, available) VALUES
    ('default-v1', 'REPAYMENT_HISTORY', 1.0, 200, 0, NULL, 0.0, TRUE),
    ('default-v1', 'BILLING_HISTORY', 1.0, 200, 0, NULL, 0.0, TRUE),
    ('default-v1', 'PAYMENT_HISTORY', 1.0, 200, 0, NULL, 0.0, TRUE),
    ('costly-repayment-v1', 'REPAYMENT_HISTORY', 10.0, 200, 0, NULL, 0.0, TRUE),
    ('costly-repayment-v1', 'BILLING_HISTORY', 1.0, 200, 0, NULL, 0.0, TRUE),
    ('costly-repayment-v1', 'PAYMENT_HISTORY', 1.0, 200, 0, NULL, 0.0, TRUE),
    ('repayment-unavailable-v1', 'REPAYMENT_HISTORY', 1.0, 200, 0, NULL, 0.0, FALSE),
    ('repayment-unavailable-v1', 'BILLING_HISTORY', 1.0, 200, 0, NULL, 0.0, TRUE),
    ('repayment-unavailable-v1', 'PAYMENT_HISTORY', 1.0, 200, 0, NULL, 0.0, TRUE),
    ('unreliable-v1', 'REPAYMENT_HISTORY', 1.0, 600, 800, 1000, 0.1, TRUE),
    ('unreliable-v1', 'BILLING_HISTORY', 1.0, 200, 0, NULL, 0.3, TRUE),
    ('unreliable-v1', 'PAYMENT_HISTORY', 1.0, 300, 400, 600, 0.0, TRUE);
