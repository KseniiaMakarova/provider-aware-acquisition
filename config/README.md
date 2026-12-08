# Shared configuration

Configuration shared by the services. `feature-groups.json` is read by both the backend (Java) and
the ML service (Python), which validate it with the same rules; `policies/` is read by the backend
only; provider scenarios are stored in the database (below). Every service refuses to start if a
file it reads is invalid.

## `feature-groups.json`

Defines which features are known when a session starts and which features each provider reveals.

| Field | Meaning |
|---|---|
| `configVersion` | Version of the grouping (currently `fg-2`); stored with every model, session and prediction |
| `dataset.recordIdColumn`, `dataset.targetColumn` | Record identifier and target; never model inputs |
| `initialFeatures` | Features observed at the start of every session |
| `providers` | Provider ID, description and the exact features one call reveals |
| `excludedColumns` | Columns that are never used (the demographic attributes) |

Rules: every feature belongs to exactly one place (initial features or one provider); the ID,
target and excluded columns may not be features. A trained model records the version it was
trained with, and the ML service refuses to run with a different version.

`archive/feature-groups-fg-1.json` is the earlier grouping, kept to reproduce the comparison in
[../docs/decisions/001-feature-grouping-fg-2.md](../docs/decisions/001-feature-grouping-fg-2.md).

## Provider scenarios (database catalog)

A scenario sets the operational characteristics of each provider without touching the feature
grouping or the model. Since Phase 4 all scenarios are stored in the backend's PostgreSQL catalog
(migration `V6__scenario_catalog.sql`) and managed through `/api/v1/scenarios`:

| Field (per provider) | Meaning |
|---|---|
| `cost` | Charged for a successful call, in experimental units (0 to 1,000,000, at most 4 decimals) |
| `latencyMs` | Simulated duration of a call; recorded, not waited for (0 to 3,600,000) |
| `latencyJitterMs` | Optional: a reproducible extra duration between 0 and this value is added to each call (0 to 600,000; default 0) |
| `timeoutMs` | Optional: a call that takes longer times out, is charged this time and reveals nothing (1 to 3,600,000; default: no timeout) |
| `available` | Unavailable providers are never selected or called |
| `failureRate` | Share of calls that fail (0 to 1); decided from the seed, the replicate, the record and the provider, so results repeat exactly |

Every scenario also has an ID, a display name, an optional description and a seed (42 unless a
custom scenario gives another). A scenario must define every configured provider.

- **Presets** are shipped with the application and cannot be deleted. The four original
  scenarios keep their IDs and values:

  | ID | Display name | Purpose |
  |---|---|---|
  | `default-v1` | Neutral providers | Same cost and latency, all available, no failures (the default) |
  | `costly-repayment-v1` | Expensive Repayment History | Repayment History costs 10 |
  | `repayment-unavailable-v1` | Repayment History unavailable | Repayment History is unavailable |
  | `unreliable-v1` | Unreliable providers | Failures, latency jitter and timeouts |

  These are demonstration scenarios from the MVP, not calibrated experimental scenarios.
- **Experimental scenario matrix** (V10, Phase 4): 17 further presets. Each is `default-v1` with one
  change, so the effect of one provider characteristic can be isolated (the two combined presets
  change two). All use seed 42. The values are synthetic experimental assumptions.

  | Group | Presets |
  |---|---|
  | Cost | `repayment-cost-2-v1`, `repayment-cost-5-v1`, `costly-repayment-v1` (cost 10, original), `repayment-cost-20-v1`, `payment-cost-5-v1` |
  | Latency (no timeout) | `repayment-latency-1s-v1`, `repayment-latency-3s-v1`, `repayment-latency-10s-v1` |
  | Availability | `billing-unavailable-v1`, `payment-unavailable-v1`, `repayment-unavailable-v1` (original), `only-billing-available-v1` |
  | Reliability (failures) | `repayment-failure-10-v1`, `repayment-failure-30-v1`, `repayment-failure-50-v1` |
  | Timeouts | `repayment-timeouts-v1` (600–1,400 ms, timeout 1,000 ms: about 50%), `payment-timeouts-v1` (300–700 ms, timeout 600 ms: about 25%) |
  | Combined | `unreliable-v1` (original), `slow-expensive-repayment-v1` (cost 5, 3,000 ms), `cheap-alternatives-v1` (Billing and Payment cost 0.5) |

  A test checks that every preset equals `default-v1` except for its stated change, and that in every
  stochastic preset the simulated timeout and success frequencies and the mean charged time agree
  with the probabilities the adaptive policy uses, for replicates 0 to 5.
- **Custom scenarios** are created by users (for example as a modified copy of a preset) and get a
  generated ID such as `custom-3f9a1c2e`.
- Stored scenarios are **never changed**; a different setting means a new scenario. Deleting a
  custom scenario only removes it from selection: it can still be read by its ID, and sessions
  keep their own snapshot of the scenario they ran with, so history stays reproducible.

Each session chooses a scenario by its ID; the default is `default-v1` (changed with
`DEFAULT_SCENARIO` for the backend or `SCENARIO=<id>` for Docker Compose).

`archive/scenarios-v1/` holds the original Phase 3 scenario files. They are no longer read by the
application; tests check that the presets in the database have exactly their values.

## `policies/`

Versioned parameters of the `ADAPTIVE` policy, read by the backend (`ADAPTIVE_POLICY_CONFIG`):

| Field | Meaning |
|---|---|
| `policyVersion` | Stored with every decision of the policy |
| `sampleSize` | Number of training records the ML service uses for one value estimate (K) |
| `costWeightBitsPerUnit` | `λ_cost`: how many bits of expected information one cost unit is worth |
| `latencyWeightBitsPerSecond` | `λ_time`: how many bits one second of simulated latency is worth |

`adaptive-v1.json` holds provisional experimental values (K = 100, 0.01, 0.005) chosen from an
exploratory analysis on the validation split; they are not calibrated or optimal values.

`static-importance-v1.json` holds the provider order of the `STATIC_IMPORTANCE` policy
(`STATIC_IMPORTANCE_CONFIG`):

| Field | Meaning |
|---|---|
| `policyVersion` | Stored with every decision of the policy |
| `order` | Every provider once, most important first: Repayment, Payment, Billing History |
| `source` | Where the order comes from: the average contribution of each provider on the validation split (decision 001) |

The order is the same for every record and never depends on the record being assessed. Sessions
store their complete policy configuration, so later changes of these files do not change earlier
sessions.
