# Architecture

This document describes the system as it is implemented now (Phase 4 in progress). Planned parts
are marked as such. Requirement IDs (FR, NFR, ER) refer to the requirements of the first
chapter.

## 1. Purpose

The platform studies **provider-aware adaptive information acquisition**: a prediction starts from
a small set of known information, and the system decides, record by record, whether to query
additional information providers. Providers differ in cost, latency, reliability and availability,
and each one reveals a group of features. The system records every decision with its explanation
so that adaptive and simple strategies can be compared on prediction quality, cost, number of calls
and time.

The data is the UCI *Default of Credit Card Clients* dataset. Providers are **simulated** from the
complete records; this is an experimental setup, not a real credit-decision system.

## 2. System context

```mermaid
flowchart LR
    R["Researcher / demo user"]
    P["Provider-Aware Acquisition Platform"]
    D[("UCI dataset<br/>(downloaded once, offline)")]
    R <-->|"start sessions, advance, inspect decisions"| P
    D -->|"training data and simulated provider records"| P
```

## 3. Containers

```mermaid
flowchart TB
    U["Browser"]
    subgraph Platform
        FE["Frontend<br/>Angular application, served by nginx"]
        BE["Backend<br/>Spring Boot: API, sessions, policies,<br/>scenarios, provider registry and simulators"]
        ML["ML service<br/>FastAPI: prediction and<br/>provider value estimation"]
        DB[("PostgreSQL<br/>sessions, steps, predictions, decisions,<br/>scenario catalog")]
        FEAT[("Label-free feature file<br/>data/features/validation.csv")]
        ART[("Model artifacts and value reference<br/>ml-service/artifacts")]
        CFG[("Shared configuration<br/>config/")]
        OFF["Offline Python pipeline<br/>prepare data, train, build reference, analyse"]
        EV["Evaluator<br/>Python: label-based metrics<br/>of experiment runs"]
        LAB[("Label-only file<br/>data/labels/validation.csv")]
        RAW[("Restricted files<br/>data/restricted: features + labels")]
    end
    U --> FE
    FE -->|"/api (REST, JSON)"| BE
    BE -->|"POST /internal/v1/predict<br/>POST /internal/v1/acquisition-value<br/>observed values + mask"| ML
    BE <-->|"SQL"| DB
    BE -->|"read-only"| FEAT
    BE -->|"read-only"| CFG
    ML -->|"read-only"| ART
    ML -->|"read-only"| CFG
    OFF --> RAW
    OFF --> FEAT
    OFF --> ART
    OFF --> LAB
    LAB -->|"read-only"| EV
    EV -->|"GET results, PUT aggregates<br/>(REST)"| BE
```

| Container | Technology | Responsibility |
|---|---|---|
| Frontend | Angular 22, Angular Material, nginx | Overview (served split and versions); accounts and assessments (start a session with a record, strategy and scenario, advance step by step or to the end, show decisions, observed information, predictions, costs and stop reasons); strategies; the scenario catalog (create, duplicate, delete custom scenarios); experiment results, read-only: the validation study (its stored runs shown as one study, key findings and limitations first, then per-scenario results). Raw run history is not shown in the frontend; it stays available through the API. Experiment runs are started through the API and scripts, not from the frontend. nginx forwards `/api` to the backend. |
| Backend | Java 25, Spring Boot 4.1 | Public REST API, session lifecycle, acquisition policies, scenarios, provider registry, simulated providers, persistence |
| ML service | Python 3.13, FastAPI, scikit-learn | Predicts the probability of default from any legal partial observation and estimates the expected information gain of each candidate provider |
| PostgreSQL | PostgreSQL 18 | Sessions with scenario snapshots, provider attempts with decision details, prediction snapshots, the provider scenario catalog |
| Offline pipeline | Python, pandas, scikit-learn | Downloads and splits the dataset, trains and selects the model, builds the value reference, analyses provider value and the estimator |
| Evaluator | Python (same image as the ML service) | Joins the results of completed validation runs with the label-only file and stores label-based metrics (aggregates only) through the backend API |

The ML service receives **only observed values, their mask and candidate provider IDs**, never a
record identifier, so it cannot look up anything else. The frontend talks only to the backend.

## 4. Backend components

```mermaid
flowchart TB
    API["api<br/>REST controllers, DTOs, errors"]
    SES["session<br/>SessionService, AcquisitionOrchestrator,<br/>InitialInformationLoader"]
    POL["policy<br/>PolicyCatalog, AdaptivePolicy,<br/>comparison strategies, Budget,<br/>DecisionDetails"]
    PRV["provider<br/>registry, executor (timeouts)"]
    SIM["provider.simulated<br/>SimulatedProvider (failures, jitter)"]
    SCN["scenario<br/>ScenarioCatalog, ProviderSettings"]
    PRED["prediction<br/>PredictionClient (HTTP):<br/>predict, estimateValue"]
    DS["dataset<br/>RestrictedRecordReader"]
    FEAT["feature<br/>FeatureConfiguration, ObservedFeatures"]
    PER["persistence<br/>JdbcSessionRepository,<br/>JdbcScenarioRepository"]
    API --> SES
    API --> SCN
    SES --> POL
    SES --> PRV
    SES --> PRED
    SES --> SCN
    SES --> DS
    PER --> SES
    PER --> SCN
    PRV --> SCN
    SIM --> PRV
    SIM --> DS
    POL --> PRV
    POL --> PRED
    DS --> FEAT
    PRED --> FEAT
    SES --> FEAT
```

| Package | Responsibility | Must not use |
|---|---|---|
| `api` | HTTP endpoints, request validation, response DTOs, error mapping | dataset, simulated providers |
| `session` | Creating sessions with a scenario, running one decision per `/advance`, history | — |
| `policy` | Deciding *acquire provider X* or *stop* from an `AcquisitionContext`, with explainable details; policy presets, configurations and budgets | dataset, simulated providers, provider executor, persistence, `PredictionClient` |
| `provider` | Provider interface, registry (definitions + scenario settings), executor (validation, timeouts, charging) | — |
| `provider.simulated` | Simulated providers that reveal their own feature group from the complete records | — |
| `scenario` | The scenario catalog: presets and custom scenarios, validation, selection, archiving | persistence (storage is behind `ScenarioRepository`) |
| `prediction` | Client for the ML service (predictions and value estimates) | dataset, provider, scenario, session |
| `dataset` | The only access to complete records, through two narrow methods | — |
| `feature` | Shared feature grouping and the legal-observation rules | any other package |
| `persistence` | SQL storage of sessions, steps, snapshots and the scenario catalog | — |

A policy may read the value-estimate *data type* from the `prediction` package, but it may not use
the `PredictionClient`: the orchestrator asks for estimates and passes them in the context. The
"must not use" rules and the absence of package cycles are checked by ArchUnit tests on every
build. Further tests run each rule against deliberately broken classes to show that the rules
really detect violations.

## 5. Data visibility boundary

The central correctness property: a policy, the value estimator and the predictive model may only
see values that have been acquired, and never the label (ER-6, NFR-8).

```mermaid
flowchart LR
    FULL[("Complete records<br/>features + label")]
    FEAT[("Label-free feature file<br/>one split")]
    REF[("Value reference<br/>training features only")]
    READER["RestrictedRecordReader"]
    INIT["InitialInformationLoader<br/>initial features only"]
    PROV["Simulated provider<br/>its own group only"]
    OBS["ObservedFeatures<br/>values + explicit mask"]
    EST["Value estimator<br/>observed values + mask + candidates"]
    POL["Policy context<br/>observed state, provider metadata,<br/>value estimates"]
    ML["Prediction request<br/>values + mask"]
    EVAL["Offline evaluation<br/>(Python, labels)"]
    FULL -->|"offline pipeline removes labels"| FEAT
    FULL -->|"training split, no IDs or labels"| REF
    FEAT --> READER
    READER --> INIT
    READER --> PROV
    INIT --> OBS
    PROV -->|"only after a successful call"| OBS
    OBS --> EST
    REF --> EST
    EST --> POL
    OBS --> POL
    OBS --> ML
    FULL -.->|"offline only"| EVAL
```

| Safeguard | Where it is enforced | How it is tested |
|---|---|---|
| Labels never reach the backend | The data pipeline writes label-free `features/<split>.csv`; the reader refuses any file whose columns are not exactly ID + model features | Python file tests; Java reader tests with target/demographic columns |
| Training records are never served | Only one split file is loaded; database check allows only `validation` or `test` | Reader and schema tests; real data compared with the split manifest |
| Test records only for final evaluation | `FINAL_EVALUATION` mode starts only with the `final-evaluation` Spring profile | Startup guard tests; verified on the packaged application |
| A session starts with the initial features only | `InitialInformationLoader` | Service, API, database and outgoing ML request checks |
| A provider reveals only its own group | Reader API offers only `initialFeatures(id)` and `providerGroup(id, provider)`; executor rejects any other result | Provider, executor and per-step API tests |
| Unacquired values are never visible | `ObservedFeatures` holds only acquired values; stored state is re-validated on every read; session responses carry provider characteristics without feature names | After every `/advance`, responses are searched for hidden feature names (API tests, smoke test); ML request masks checked step by step |
| Value estimates use only permitted information | The estimator receives the observed values, mask and candidates; its reference sample holds only the 19 training features, without IDs, labels or demographics | Builder reads only the train split; artifact content tests; estimates depend only on the request; the running service loads no data or training code |
| Policies cannot reach data or outcomes | `AcquisitionContext` has no record identifier; policies see scenario-derived probabilities, never the simulated draw of a call; ArchUnit rules | Architecture tests, including a rule against `PredictionClient` |
| Missing ≠ zero | Missing values come only from the mask; masks must be whole groups | Java and Python mask tests; zero-value tests |
| Online inference independent of training data | `ml_service.inference` imports no data/training/analysis code | Static and runtime import tests |
| Physical separation in containers | Backend container mounts only the validation feature file; ML container mounts only model artifacts and has no published port; the evaluator container mounts only the validation label file (ID, label) | Verified in the running Compose stack |
| Labels reach the platform only as aggregates | The evaluator sends metrics with intervals; the backend refuses evaluation payloads with per-record keys (`recordId`, `label`, `finalProbability`, ...) and test-split runs (until the freeze manifest) | Python and backend tests; smoke test checks the stored evaluation |

## 6. Feature grouping, model and value estimation

### 6.1 Feature grouping

`config/feature-groups.json` is read by both Java and Python (version **fg-2**):

| Source | Features |
|---|---|
| Initial information (known at the start) | `LIMIT_BAL`, `BILL_AMT1`, `PAY_AMT1` |
| Repayment History provider | `PAY_0`, `PAY_2`–`PAY_6` |
| Billing History provider | `BILL_AMT2`–`BILL_AMT6` |
| Payment History provider | `PAY_AMT2`–`PAY_AMT6` |

The demographic columns are excluded. Because the initial features are always known and providers
reveal whole groups, every session is in one of **8 observation states**. The grouping was refined
from the first chapter's version during Phase 2; the reasons and evidence are in
[decisions/001-feature-grouping-fg-2.md](decisions/001-feature-grouping-fg-2.md).

### 6.2 Model

A single *mask-aware* gradient-boosting model is used for every state and every strategy, so
differences between strategies come from what was acquired, not from different models. Hidden
groups enter the model as missing values (only through the mask) plus one indicator per group; the
model is trained on every training record in all 8 states. It is selected on the validation split
by mean ROC-AUC over the 8 states; the test split is never used for selection. Full-information
models (logistic regression, gradient boosting on all 19 features) are trained as offline
references.

| Validation ROC-AUC (fg-2) | Initial state | All providers | Mean of 8 states |
|---|---|---|---|
| Mask-aware gradient boosting (deployed) | 0.683 | 0.772 | 0.739 |
| Full-information gradient boosting (reference) | — | 0.767 | — |

Per-state PR-AUC, Brier score and log loss are written to the validation report by the training
command.

### 6.3 Expected information gain

For the observed values `x_o` and a candidate provider group `g`, the ML service (method
`knn-eig-v1`):

1. takes the `K` (default 100) training records nearest to `x_o`, measured on the observed features
   only (amounts on a signed-log scale, all features standardized; ties by row order, so results
   are deterministic);
2. fills group `g` with each neighbor's values, keeps the record's own observed values, and predicts
   with the deployed model: `p_k`;
3. returns `EIG_g = H(p̄) − mean_k H(p_k)` in bits, with `p̄ = mean_k p_k` and the binary entropy
   `H` in base 2.

EIG is the mutual information between the outcome and the group's values under the model and the
sampled values: never negative, and zero when the group cannot change the prediction. It measures
how much the prediction may change, **not** a guaranteed reduction of prediction error; it looks
one provider ahead and depends on the neighbor approximation and the model's probabilities. The
reference sample (`artifacts/value-reference/`) is built offline from the training split only.
Details and the exploratory validation check are in
[decisions/002-adaptive-acquisition.md](decisions/002-adaptive-acquisition.md).

## 7. Acquisition session

### 7.1 Lifecycle

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: POST /sessions<br/>scenario snapshot, initial features, prediction #0
    ACTIVE --> ACTIVE: /advance → ACQUIRED<br/>(new values, new prediction)
    ACTIVE --> ACTIVE: /advance → PROVIDER_FAILED<br/>(failure or timeout, no values)
    ACTIVE --> COMPLETED: /advance → STOPPED<br/>(stop reason and explanation)
    COMPLETED --> [*]
```

Stop reasons: `ALL_PROVIDERS_ACQUIRED`, `NO_FEASIBLE_PROVIDERS` (remaining providers failed or are
unavailable), `BUDGET_EXHAUSTED` (providers remain but none fits the budget),
`INSUFFICIENT_EXPECTED_BENEFIT` (the adaptive policy found no provider worth its price),
`CONFIDENT_ENOUGH` (the simple threshold policy) and `INITIAL_INFORMATION_ONLY` (the
initial-information reference).

### 7.2 One `/advance`

```mermaid
sequenceDiagram
    participant C as Client
    participant O as Orchestrator
    participant DB as PostgreSQL
    participant ML as ML service
    participant P as Policy
    participant E as Provider executor
    C->>O: POST /sessions/{id}/advance
    O->>DB: claim session (atomic UPDATE, lease 30 s)
    alt already claimed or finished
        O-->>C: 409
    end
    O->>DB: read current state and scenario snapshot
    opt policy uses value estimates and a provider is feasible
        O->>ML: acquisition-value(observed values + mask, feasible providers)
        ML-->>O: expected information gain per provider
    end
    O->>P: selectNext(observed state, provider metadata, estimates)
    alt Stop
        O->>DB: complete session with stop explanation and details, release claim (one transaction)
        O-->>C: STOPPED
    else Acquire provider
        O->>E: execute(provider, session scenario)
        E-->>O: values of that group, failure or timeout
        opt success
            O->>ML: predict(observed values + mask)
            ML-->>O: probability
        end
        O->>DB: save step with decision details, prediction, new state, release claim (one transaction, only if still claimed)
        O-->>C: ACQUIRED or PROVIDER_FAILED
    end
```

No database transaction is open during the ML and provider calls. If anything fails before saving
(for example the ML service is unavailable), the claim is released and the session is unchanged;
if the process crashes, the claim expires. Only one advance per session can run at a time.

### 7.3 Provider simulation rules

| Situation | Selectable | Step recorded | Cost charged | Simulated time | Values | New prediction |
|---|---|---|---|---|---|---|
| Provider unavailable | No | No | 0 | 0 | — | No |
| Call succeeds | Yes | Yes | Configured cost | Latency + jitter | Its own group | Yes |
| Call fails | Yes | Yes, type `FAILURE` | 0 | Latency + jitter | — | No |
| Call exceeds the timeout | Yes | Yes, type `TIMEOUT` | 0 | The timeout | — | No |

Time is **virtual**: it is recorded, not waited for, so experiments run quickly and simulated time
stays separate from real processing time (NFR-12) and from the real HTTP timeouts to the ML service
(1 s connect, 3 s read). The duration of a call is `latencyMs + j` with `j` uniform in
`0..latencyJitterMs`; a call longer than `timeoutMs` times out (checked first); otherwise it fails
with the configured failure rate. Jitter and failures are drawn from separate streams seeded by the
scenario seed, the session's replicate, the record and the provider, so the same scenario and
replicate always give the same outcomes (NFR-6). A failed or timed-out provider is not retried in
the same session. Costs are experimental units.

**Replicates and pairing.** Interactive sessions use replicate 0, whose seed is the scenario seed
itself, so all sessions keep the outcomes they had before replicates existed. Experiment runs use
replicates 1, 2, … for repeated stochastic trials; each gets its own seed derived from the scenario
seed. The outcome of a call depends only on the seed, the record and the provider, never on the
policy, the call order or earlier outcomes, so two policies that call the same provider for the
same record in the same replicate see the same outcome (paired comparisons). Scenarios with the
same seed but different failure rates compare the same random number with different rates, so
their failures are nested.

The real time spent inside each provider call is stored per step in microseconds, separately from
the simulated latency.

### 7.4 Scenarios

All scenarios are stored in a catalog in PostgreSQL (migration V6). Every session chooses one
selectable scenario when it is created (default `default-v1`) and stores a snapshot of it, so later
changes to the catalog never change how the session continues or is explained. One backend serves
sessions with different scenarios.

- **Presets** are shipped with the application (migrations) and cannot be deleted. The four
  original scenarios keep their IDs and values; only friendly display names were added:

  | Scenario | Display name | Purpose |
  |---|---|---|
  | `default-v1` | Neutral providers | All providers cost 1, take 200 ms, are available and never fail |
  | `costly-repayment-v1` | Expensive Repayment History | Repayment History costs 10 |
  | `repayment-unavailable-v1` | Repayment History unavailable | Repayment History is unavailable |
  | `unreliable-v1` | Unreliable providers | Failures, latency jitter and timeouts |

  These are demonstration scenarios, not calibrated to real providers.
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
- **Custom scenarios** are created through the API with any valid values (for example as a
  modified copy of a preset) and get a generated ID (`custom-` + 8 hex digits).
- Stored scenarios are **immutable**: there is no update; the database refuses changes and deletes
  with triggers. Deleting a custom scenario **archives** it: it is no longer selectable, but it can
  still be read by its ID, and sessions keep their snapshot.

Until Phase 3 the scenarios were JSON files read at startup; those files are kept in
`config/archive/scenarios-v1/`, and tests (unit and end-to-end) check that the presets in the
database have exactly their values.

### 7.5 Policies

`AcquisitionPolicy` receives an `AcquisitionContext` (observed values and mask, latest probability,
all providers with their scenario characteristics, feasible and attempted providers, totals, the
budget, the providers it excludes, a random seed derived from the record and replicate and, for
policies that ask for them, the value estimates of the feasible providers) and returns
`Acquire(provider, reason, details)` or `Stop(reason, explanation, details)`. Policies never call
providers or the ML service and never store anything.

| Policy family | Behavior |
|---|---|
| `ADAPTIVE` | Provider-aware adaptive policy (below) |
| `FULL_ACQUISITION` | Reference: every available provider, in configuration order |
| `FIXED_ORDER` | Configuration order, the same for every record |
| `STATIC_IMPORTANCE` | Fixed order of importance from validation results: Repayment, Payment, Billing |
| `COST_FIRST` | Cheapest feasible provider first |
| `LATENCY_FIRST` | Feasible provider with the lowest expected time first |
| `RANDOM` | A reproducible random order per session |
| `SIMPLE_THRESHOLD` | Next provider of the importance order while the prediction is uncertain (`H(p) > h`) |
| `INITIAL_ONLY` | Never acquires (lower reference) |

**Presets and configurations.** `GET /api/v1/policies` lists one preset per family plus
`REPAYMENT_FIRST` (static importance with a one-call budget). A session may change a preset's
parameters and budget; it stores its complete configuration (family, version, every parameter,
budget) with a stable key, so it never depends on later changes of presets or files.

**Budgets** limit attempts, charged cost and simulated time. The orchestrator enforces them for
every policy alike before the policy decides: a provider that could exceed a limit is not offered
(status `OVER_BUDGET`), and when providers remain but none fits, the session stops with
`BUDGET_EXHAUSTED`. Exact semantics are in
[decisions/003-comparison-strategies-and-budgets.md](decisions/003-comparison-strategies-and-budgets.md).
All policies use the same model and session lifecycle.

**Adaptive decision rule.** For every feasible provider `g`:

```text
s_g     = (1 − f_g) · (1 − t_g)                        probability that the call returns the features
price_g = λ_cost · s_g · cost_g + λ_time · E[time_g]   bits
score_g = s_g · EIG_g − price_g                        bits
```

`f_g` is the failure rate, `t_g` the probability of a timeout and `E[time_g]` the mean simulated
time charged per call (`E[min(latency + jitter, timeout)]`, in seconds), all derived from the
session's scenario. Cost is charged only on success, time always. The policy acquires the provider
with the highest strictly positive score (ties: configuration order) and stops with
`INSUFFICIENT_EXPECTED_BENEFIT` when no score is positive. Without timeouts and jitter the rule is
`(1 − f)·EIG − λ_cost·(1 − f)·cost − λ_time·latency`. The parameters are versioned in
`config/policies/adaptive-v1.json` (`K = 200`, `λ_cost = 0.005` bits per cost unit,
`λ_time = 0.005` bits per second), selected on the validation split by the procedure of decision 004.
The earlier provisional values were `K = 100` and `λ_cost = 0.01`; sessions created with them keep
their stored configuration.

Every decision stores its details: policy and version, parameters, the estimate's method and
versions and, for every provider, its status (`FEASIBLE`, `ACQUIRED`, `FAILED_EARLIER`,
`UNAVAILABLE`, `OVER_BUDGET`), characteristics, success probability, expected time and, for the
adaptive policy, expected information gain, price, score and whether it was chosen.

### 7.6 Experiment runs

A run evaluates policy configurations on records of the served split under scenario snapshots. A
**unit** is one record under one policy configuration, scenario and replicate. Replicates (1, 2, ...)
are used only where outcomes can differ: in stochastic scenarios (a failure rate strictly between
0 and 1, or latency jitter) and for the `RANDOM` policy; other units run once.

```mermaid
flowchart LR
    REQ["POST /experiments<br/>records, policies, scenarios, replicates"] --> VAL["Validate everything,<br/>store run with snapshots,<br/>config hash, versions"]
    VAL --> Q[("experiment_run<br/>QUEUED")]
    Q --> RUN["Runner (background):<br/>units in batches, small thread pool"]
    RUN --> UNIT["Unit = normal session:<br/>SessionService + AcquisitionOrchestrator<br/>(in-memory storage, cached ML client)"]
    UNIT --> RES[("experiment_result<br/>one row per unit")]
    RES --> SUM["Summary and export<br/>(no labels)"]
```

- **Same code path.** Each unit is created and advanced by the same `SessionService` and
  `AcquisitionOrchestrator` as interactive sessions, with the same policies, budgets, executor and
  simulated providers. Only two parts differ: sessions are kept in memory (not written to the
  session tables) and the ML client is cached for the run. Tests and the smoke test check that
  units give exactly the results of interactive sessions.
- **Cache.** Predictions and value estimates are deterministic functions of their inputs, so each
  is computed once per run. The key holds the observed values and mask, `K` and the candidate; EIG of
  a candidate does not depend on the other candidates. The first response fixes the model, reference
  and method versions; a response with other versions stops the run instead of mixing them.
- **Lifecycle.** `QUEUED`, `RUNNING`, then `COMPLETED`, `CANCELLED` (between batches) or `FAILED`
  (for example when the ML service stays unavailable after retries). Results are stored per batch
  and are unique per unit, so a failed or cancelled run can be **resumed** and only missing units
  run. Runs that were active when the backend stopped are marked failed at startup and can be
  resumed. Only one run can be queued or running at a time (a database index enforces it);
  interactive sessions keep working meanwhile.
- **Provenance.** A run stores its record IDs, complete policy configurations (with keys), scenario
  snapshots, replicates, feature configuration, model and reference versions, the code version
  (`CODE_VERSION`) and a SHA-256 hash of its configuration.
- **Results** hold probabilities, costs, simulated and real times, attempts, acquisitions,
  failures, timeouts, the stop reason and every call (provider, outcome, probability after, EIG and
  score at the decision); never feature values or labels. The summary gives cost and simulated time
  (mean, median, 95th percentile), calls, stop reasons and provider use per policy and scenario.
  Label-based quality metrics are computed by the evaluator (below).

### 7.7 Offline evaluation

The evaluator (`python -m ml_service.evaluation`, and the `evaluator` container that watches for
completed validation runs) reads a run's results through the API, joins them with the label-only
file of the run's split and stores aggregates through `PUT /api/v1/experiments/{id}/evaluation`:

- per policy and scenario: ROC-AUC, PR-AUC (average precision), log loss (nats) and Brier score
  of the final probabilities, plus cost, simulated time, attempts, acquisitions, failures and
  timeouts; each with a 95% interval;
- paired differences of every configuration against full acquisition without a budget, in the same
  scenario;
- groups of configurations whose provider calls are identical for every record and replicate, so
  the same behavior is never counted as two baselines (decision 003);
- the label file's SHA-256, the bootstrap settings and the evaluator version.

Every metric is computed within a replicate over all records and averaged over replicates.
Intervals come from a paired bootstrap over records (2,000 samples): one set of record weights is
used for every configuration, scenario and replicate, so differences stay paired by record and by
simulated outcome. A run is evaluated only if every unit has a result; a configuration with a failed
unit gets no metrics and no comparisons and is listed as incomplete (`complete: false`). Test-split
runs are refused until the freeze manifest exists.

## 8. Data model

```mermaid
erDiagram
    ACQUISITION_SESSION ||--o{ ACQUISITION_STEP : "attempts"
    ACQUISITION_SESSION ||--|{ PREDICTION_SNAPSHOT : "predictions"
    ACQUISITION_SESSION {
        uuid id PK
        string record_id
        string dataset_split "validation or test"
        string access_mode
        string policy_id
        string scenario_version
        jsonb scenario_snapshot "settings the session runs with"
        string feature_config_version
        string model_version
        string status "ACTIVE, COMPLETED, FAILED"
        string stop_reason
        string stop_explanation
        jsonb stop_decision_details
        jsonb observed_features "acquired values only"
        jsonb acquired_providers
        decimal total_cost
        bigint accumulated_simulated_ms
        bigint execution_ms
        uuid advance_token "claim"
        timestamptz advance_claimed_at
        int replicate "0 for interactive sessions"
        jsonb policy_config "complete policy configuration"
    }
    ACQUISITION_STEP {
        uuid id PK
        uuid session_id FK
        int step_number
        string provider_id
        string decision_reason
        jsonb decision_details
        string status "SUCCESS or FAILED"
        string failure_type "FAILURE or TIMEOUT"
        string failure_reason
        jsonb returned_features
        decimal configured_cost
        decimal charged_cost
        bigint simulated_latency_ms
        bigint execution_ms
        bigint provider_execution_us "real time of the provider call"
        int prediction_sequence_number
    }
    PREDICTION_SNAPSHOT {
        uuid id PK
        uuid session_id FK
        int sequence_number
        double probability
        jsonb observed_mask
        string model_version
        string feature_config_version
    }
    PROVIDER_SCENARIO ||--|{ PROVIDER_SCENARIO_SETTING : "one per provider"
    PROVIDER_SCENARIO {
        string id PK
        string display_name
        string description
        string kind "PRESET or CUSTOM"
        bigint seed
        timestamptz created_at
        timestamptz archived_at "custom scenarios only"
    }
    PROVIDER_SCENARIO_SETTING {
        string scenario_id PK
        string provider_id PK
        decimal cost
        bigint latency_ms
        bigint latency_jitter_ms
        bigint timeout_ms
        double failure_rate
        boolean available
    }
    EXPERIMENT_RUN ||--o{ EXPERIMENT_RESULT : "one per unit"
    EXPERIMENT_RUN {
        uuid id PK
        string name
        string status "QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED"
        string dataset_split
        jsonb record_selection
        jsonb record_ids
        int replicates
        jsonb policies "complete configurations"
        jsonb scenarios "snapshots"
        string model_version
        string reference_version
        string code_version
        string config_hash
        int total_units
        int done_units
        int failed_units
        boolean cancel_requested
    }
    EXPERIMENT_RESULT {
        uuid run_id PK
        int policy_index PK
        int scenario_index PK
        string record_id PK
        int replicate PK
        string status "OK or ERROR"
        double initial_probability
        double final_probability
        decimal total_cost
        bigint simulated_ms
        int attempts
        int acquisitions
        int failures
        int timeouts
        string stop_reason
        jsonb steps "provider, outcome, probability after, EIG, score"
        jsonb first_decision_eig "EIG of every estimated provider at the first decision"
        bigint execution_us
    }
```

Sessions reference their scenario only by ID and keep a full snapshot, so there is no foreign key
from sessions to the catalog.

Database constraints enforce: one attempt per provider per session; unique step and prediction
numbers (predictions are never overwritten); a successful step has values and no failure type, a
failed step has a reason and a failure type; probabilities between 0 and 1; a finished session has
a stop reason and a stop explanation. Decision details contain no feature values. The schema is
managed by Flyway (`backend/src/main/resources/db/migration`, V1–V10; V9 stores one evaluation per run, V10
adds the experimental scenario matrix). The catalog tables also
check every value range, and triggers refuse to change or delete stored scenarios.

## 9. API

| Method and path | Purpose |
|---|---|
| `GET /api/v1/policies` | Policy presets with their family, version, description, parameters, budget and key |
| `GET /api/v1/system` | Served split, record count, feature configuration and the ML service's loaded model and value reference versions; no data values |
| `GET /api/v1/scenarios` | Selectable catalog scenarios (default first, then presets, then custom ones) with every provider's characteristics |
| `GET /api/v1/scenarios/{id}` | One scenario, also after it was deleted (archived) |
| `POST /api/v1/scenarios` | Create a custom scenario |
| `DELETE /api/v1/scenarios/{id}` | Delete (archive) a custom scenario |
| `GET /api/v1/providers?scenarioId=` | Providers with their features and characteristics in a scenario (default if omitted) |
| `POST /api/v1/sessions` `{"recordId", "policyId", "scenarioId", "policyParameters", "budget"}` | Start a session with a policy preset (`scenarioId`, `policyParameters` and `budget` optional); returns 201 with the initial prediction |
| `GET /api/v1/sessions/{id}` | Observed values and mask, provider characteristics, acquired and remaining providers, predictions, steps with decision details, totals, stop reason and explanation |
| `POST /api/v1/sessions/{id}/advance` | One decision: `ACQUIRED`, `PROVIDER_FAILED` or `STOPPED`, with its reason and details |
| `GET /api/v1/records?page=&size=&search=` | Records of the served split with their initial information only (no risk score) |
| `GET /api/v1/sessions?page=&size=&policyId=&scenarioId=&status=&recordId=&search=` | Stored sessions, newest first, with their outcome so far; `recordId` exact, `search` keeps record IDs that contain it |
| `POST /api/v1/experiments` | Start a run: `name`, `records` (`ALL`, `SAMPLE` with size and seed, or `LIST`), `policies` (presets with optional parameters and budget), `scenarioIds`, `replicates` |
| `POST /api/v1/experiments/preview` | The same request, validated without starting a run: unit count per scenario and in total, configuration hash |
| `GET /api/v1/experiments`, `GET /api/v1/experiments/{id}` | Runs with configuration, versions, progress and evaluation state (`evaluationStatus` `OK`/`ERROR` or none yet, with the evaluator's note) |
| `POST /api/v1/experiments/{id}/cancel`, `/resume` | Stop after the current batch; continue a failed or cancelled run |
| `GET /api/v1/experiments/{id}/summary` | Cost, simulated time, calls, stop reasons and provider use per policy and scenario |
| `GET /api/v1/experiments/{id}/results?page=&size=&policyIndex=&scenarioIndex=&recordId=` | Unit results |
| `GET /api/v1/experiments/{id}/export?format=csv` or `json` | All results (CSV), or the run with record IDs and all results (JSON) |
| `GET /api/v1/experiments/{id}/evaluation`, `PUT` (evaluator only) | Label-based metrics with intervals, paired differences and groups of identical behavior (aggregates only) |
| `POST /internal/v1/predict` (ML service) | Probability for observed values and mask |
| `POST /internal/v1/acquisition-value` (ML service) | Expected information gain of candidate providers for observed values and mask |

The two ML endpoints are not exposed outside the backend network. Errors have the form
`{"error": "...", "message": "..."}`, plus `details` when there are several problems:

| Status | Codes |
|---|---|
| 400 | `INVALID_REQUEST` (including unknown fields), `UNSUPPORTED_POLICY`, `INVALID_POLICY`, `INVALID_SCENARIO` and `INVALID_EXPERIMENT` (every invalid value in `details`), `UNSUPPORTED_SCENARIO` |
| 404 | `RECORD_NOT_AVAILABLE` (not in the served split), `SESSION_NOT_FOUND`, `SCENARIO_NOT_FOUND`, `EXPERIMENT_NOT_FOUND`, `EVALUATION_NOT_FOUND`, `NOT_FOUND` (unknown path) |
| 405 | `METHOD_NOT_ALLOWED` |
| 409 | `SESSION_NOT_ACTIVE`, `ADVANCE_IN_PROGRESS`, `ADVANCE_DISCARDED`, `SCENARIO_PROTECTED` (a preset or the default cannot be deleted), `EXPERIMENT_IN_PROGRESS` (another run is active), `EXPERIMENT_STATE` (for example resuming a completed run) |
| 415 | `INVALID_REQUEST` (body is not JSON) |
| 500 | `INTERNAL_ERROR` (a provider broke its contract, or an unexpected error; details only in the log) |
| 502 | `ML_SERVICE_REJECTED` |
| 503 | `ML_SERVICE_UNAVAILABLE` (nothing is created or changed) |

## 10. Configuration

| File | Content |
|---|---|
| `config/feature-groups.json` | Initial features, provider groups, excluded columns (read by Java and Python) |
| `config/archive/scenarios-v1/*.json` | The original Phase 3 scenario files (history; the scenarios now live in the database catalog) |
| `config/policies/adaptive-v1.json` | Versioned parameters of the adaptive policy |
| `config/policies/static-importance-v1.json` | Versioned provider order of the static importance policy, with its source |
| `data/dataset-source.json` | Dataset URL, checksum, split method and seed |
| `backend/src/main/resources/application.yaml` | Backend settings; every path and URL can be overridden by environment variables |

## 11. Deployment

```mermaid
flowchart TB
    subgraph Host["Developer machine (Docker Desktop)"]
        subgraph Compose["docker compose --profile app"]
            FE["frontend :4200 → nginx :80"]
            BE["backend :8080"]
            ML["ml-service :8000<br/>(internal only)"]
            PG[("postgres :5432")]
        end
        F1[/"config/ (read-only)"/]
        F2[/"data/features/validation.csv (read-only)"/]
        F3[/"ml-service/artifacts (read-only)"/]
    end
    FE --> BE --> ML
    BE --> PG
    F1 --> BE
    F2 --> BE
    F1 --> ML
    F3 --> ML
```

Without the `app` profile, `docker compose up -d` starts only PostgreSQL, for development where
the other services run from the IDE or a terminal. Images use pinned versions and run as non-root
users. The dataset, model and value reference are not part of any image; they are generated
locally and mounted. The ML service runs several worker processes (`ML_WORKERS`, default 4 in
Compose) with one computation thread each (`OMP_NUM_THREADS=1`): the model scores small batches, and
one Python process serves one CPU-bound request at a time, so parallel experiment units need
parallel processes. The `evaluator` container uses the same image with another command and mounts
only `data/labels/validation.csv`.

## 12. Testing

| Part | Tests | Main tools |
|---|---|---|
| ML service | 228 | pytest; synthetic data for unit tests; real-data tests skip until the data and reference are prepared |
| Backend | 319, including 3 contract tests that run when the ML service is up | JUnit 5, AssertJ, Mockito, Testcontainers (real PostgreSQL), ArchUnit |
| Frontend | 48 unit tests, 7 browser tests | Vitest, Angular HTTP testing; Playwright on a throwaway copy of the stack (`scripts/test_stack.py e2e`) |
| Whole system | `scripts/smoke_test.py` (57 checks; 59 with `--compose`, which adds the frontend page and the evaluator) | A fixed-order session, the MVP checks (adaptive early stop, stop without providers, expensive and unavailable Repayment History, failures and timeouts, full acquisition, no leakage), the comparison strategy checks (repayment first, budgets, cost first, initial only, random, simple threshold), the experiment checks (record and session lists, a run equal to interactive sessions, summary, export without labels) and the scenario catalog checks (presets equal the original files, protected presets, invalid input, custom scenario in a session, deletion keeps history) through the public API |

## 13. Design decisions

| ID | Decision |
|---|---|
| D1 | Modular Spring Boot monolith with internal simulated providers behind an `InformationProvider` interface; separate FastAPI service for inference |
| D2 | Policies decide, the orchestrator acts: policies never call providers or the ML service, and never store data |
| D3 | Virtual provider latency; simulated time and real processing time stored separately |
| D4 | Labels physically separated from the backend's data; offline metrics computed in Python |
| D5 | Eight observation states; group-level mask validation; one mask-aware model for all strategies |
| D6 | One shared feature configuration file for Java and Python, with a version checked against the model |
| D7 | Validation split for development, test split only in final-evaluation mode |
| D8 | Committed split manifest and dataset checksum; data and models regenerated, not committed |
| D9 | Atomic claim per session for `/advance`; no transaction during external calls |
| D10 | Package boundaries checked by ArchUnit |
| D11 | Feature grouping fg-2 (see decision 001) |
| D12 | Persistence with plain SQL (`JdbcClient`) instead of JPA, for JSONB columns and the atomic claim |
| D13 | Backend runs in UTC |
| D14 | Value estimation in Python (nearest-neighbor sampling + expected information gain, training-derived reference), decision and stopping in Java (see decision 002) |
| D15 | Adaptive score: expected information gain weighted by the success probability minus the price of expected cost and time; stop when no score is positive; parameters versioned in `config/policies` |
| D16 | Explicit `FULL_ACQUISITION` reference; `FIXED_ORDER` kept unchanged |
| D17 | Scenarios chosen per session and stored as a snapshot; simulated timeouts and seeded jitter, separate from real HTTP timeouts |
| D18 | Every acquire and stop decision stored with its details and explanation |
| D19 | Replicate index in the seed of simulated outcomes; replicate 0 for interactive sessions keeps all earlier outcomes |
| D20 | All provider scenarios in one PostgreSQL catalog: immutable presets and custom scenarios, archiving instead of deleting, session snapshots unchanged |
| D21 | Comparison strategies as policy families with presets; budgets enforced centrally for every policy; complete policy configuration stored per session (decision 003) |
| D22 | Experiment units run through the session service and orchestrator with in-memory storage and a run cache; one active run; resumable batches; results without feature values or labels |
| D23 | Label-based metrics only from the offline evaluator, which alone reads a label-only file and stores aggregates through the API; per-replicate metrics and a paired record bootstrap |

## 14. Not implemented yet

- The final evaluation on the test split.
- Starting, cancelling or resuming experiment runs, and the raw run history, in the frontend: by decision,
  experiments are research runs over thousands of accounts, controlled and inspected through the API and
  scripts; the frontend shows the study results only.
- Authentication (the platform is a local research tool).
