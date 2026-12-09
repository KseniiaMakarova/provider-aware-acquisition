-- Sessions stored before V7 have no policy configuration and were read with the current preset of
-- their policy ID. The defaults of the adaptive preset change after the validation selection
-- (decision 004), so these sessions get the configuration they actually ran with. Until this
-- change the presets were never modified: ADAPTIVE always had K = 100, cost weight 0.01 and time
-- weight 0.005 (also recorded in the decision details of every adaptive step), FULL_ACQUISITION has
-- no parameters, and FIXED_ORDER followed the provider order of feature configuration fg-2.
-- Sessions of another feature configuration keep NULL and the preset fallback.

UPDATE acquisition_session
SET policy_config = '{"presetId": "ADAPTIVE", "family": "ADAPTIVE", "version": "adaptive-v1",
    "parameters": {"sampleSize": 100, "costWeightBitsPerUnit": 0.01, "latencyWeightBitsPerSecond": 0.005},
    "budget": {"maxAttempts": null, "maxCost": null, "maxSimulatedMs": null}}'::jsonb
WHERE policy_config IS NULL AND policy_id = 'ADAPTIVE';

UPDATE acquisition_session
SET policy_config = '{"presetId": "FULL_ACQUISITION", "family": "FULL_ACQUISITION", "version": "full-acquisition-v1",
    "parameters": {}, "budget": {"maxAttempts": null, "maxCost": null, "maxSimulatedMs": null}}'::jsonb
WHERE policy_config IS NULL AND policy_id = 'FULL_ACQUISITION';

UPDATE acquisition_session
SET policy_config = '{"presetId": "FIXED_ORDER", "family": "FIXED_ORDER", "version": "fixed-order-v1",
    "parameters": {"order": ["REPAYMENT_HISTORY", "BILLING_HISTORY", "PAYMENT_HISTORY"]},
    "budget": {"maxAttempts": null, "maxCost": null, "maxSimulatedMs": null}}'::jsonb
WHERE policy_config IS NULL AND policy_id = 'FIXED_ORDER' AND feature_config_version = 'fg-2';
