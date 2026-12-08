-- Scenarios used only by tests, added to the catalog by tests that set
-- spring.flyway.locations=classpath:db/migration,classpath:db/test-scenarios.
INSERT INTO provider_scenario (id, display_name, description, kind, seed, created_at) VALUES
    ('test-billing-fails', 'Billing fails', 'Billing History always fails', 'PRESET', 42, '2026-01-01 00:00:00+00'),
    ('test-billing-unavailable', 'Billing unavailable', 'Billing History unavailable', 'PRESET', 42,
     '2026-01-01 00:00:00+00'),
    ('test-timeouts', 'Timeouts',
     'Repayment History works; Billing History always fails; Payment History always times out (800 ms > 500 ms)',
     'PRESET', 42, '2026-01-01 00:00:00+00'),
    ('test-jitter', 'Jitter',
     'Every provider takes 100-1100 ms and fails half of the time, so replicates give visibly different outcomes',
     'PRESET', 42, '2026-01-01 00:00:00+00')
ON CONFLICT (id) DO NOTHING;

INSERT INTO provider_scenario_setting
    (scenario_id, provider_id, cost, latency_ms, latency_jitter_ms, timeout_ms, failure_rate, available) VALUES
    ('test-billing-fails', 'REPAYMENT_HISTORY', 1.0, 200, 0, NULL, 0.0, TRUE),
    ('test-billing-fails', 'BILLING_HISTORY', 1.0, 450, 0, NULL, 1.0, TRUE),
    ('test-billing-fails', 'PAYMENT_HISTORY', 2.5, 200, 0, NULL, 0.0, TRUE),
    ('test-billing-unavailable', 'REPAYMENT_HISTORY', 1.0, 200, 0, NULL, 0.0, TRUE),
    ('test-billing-unavailable', 'BILLING_HISTORY', 1.0, 200, 0, NULL, 0.0, FALSE),
    ('test-billing-unavailable', 'PAYMENT_HISTORY', 2.5, 200, 0, NULL, 0.0, TRUE),
    ('test-timeouts', 'REPAYMENT_HISTORY', 1.0, 200, 0, NULL, 0.0, TRUE),
    ('test-timeouts', 'BILLING_HISTORY', 1.0, 450, 0, NULL, 1.0, TRUE),
    ('test-timeouts', 'PAYMENT_HISTORY', 2.0, 800, 0, 500, 0.0, TRUE),
    ('test-jitter', 'REPAYMENT_HISTORY', 1.0, 100, 1000, NULL, 0.5, TRUE),
    ('test-jitter', 'BILLING_HISTORY', 1.0, 100, 1000, NULL, 0.5, TRUE),
    ('test-jitter', 'PAYMENT_HISTORY', 1.0, 100, 1000, NULL, 0.5, TRUE)
ON CONFLICT (scenario_id, provider_id) DO NOTHING;
