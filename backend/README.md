# Backend

Spring Boot 4.1 application (Java 25) that runs acquisition sessions: it starts a session from a
record's initial information, asks a policy which provider to query next, calls the simulated
provider, gets a prediction from the ML service for the observed values only, and stores every
step in PostgreSQL. See [../docs/architecture.md](../docs/architecture.md) for the design.

## Running

Prerequisites: JDK 25, Docker, and the generated files from the
[main README](../README.md#step-1--prepare-the-data-and-train-the-model-once)
(`data/features/validation.csv`; the ML service needs `ml-service/artifacts`).

```powershell
docker compose up -d          # from the repository root: PostgreSQL
.\mvnw spring-boot:run        # from backend/ (Linux/macOS: ./mvnw spring-boot:run)
```

The API is then on http://localhost:8080. The ML service must be running for sessions to be
created (see [../ml-service/README.md](../ml-service/README.md)).

In IntelliJ IDEA, run `BackendApplication` with the working directory set to `backend` (relative
paths to `../config` and `../data` are resolved from there). `TestBackendApplication` (in the test
sources) starts the backend with a temporary PostgreSQL container instead of the Compose database.

## API

| Method and path | Purpose |
|---|---|
| `GET /api/v1/providers?scenarioId=` | Providers, their features and their characteristics in a scenario (default scenario if omitted): cost, latency, jitter, timeout, availability, failure rate and the derived timeout and success probabilities |
| `GET /api/v1/scenarios` | Selectable catalog scenarios (default first, then presets, then custom ones) with every provider's characteristics |
| `GET /api/v1/scenarios/{id}` | One scenario, also after it was deleted (archived) |
| `POST /api/v1/scenarios` `{"displayName", "description", "seed", "providers": {...}}` | Create a custom scenario (generated ID); 400 `INVALID_SCENARIO` lists every invalid value in `details` |
| `DELETE /api/v1/scenarios/{id}` | Delete (archive) a custom scenario; 409 `SCENARIO_PROTECTED` for presets |
| `GET /api/v1/policies` | Policy presets with their family, version, parameters, budget and key |
| `GET /api/v1/system` | The served split, the number of records, the feature configuration and the versions the ML service has loaded (from its `/health`; `available: false` if it cannot be reached); no data values |
| `POST /api/v1/sessions` `{"recordId", "policyId", "scenarioId", "policyParameters", "budget"}` | Start a session with a policy preset (`scenarioId` optional, the default scenario if omitted; `policyParameters` and `budget` optional, e.g. `"budget": {"maxAttempts": 2, "maxCost": 5, "maxSimulatedMs": 1000}`); returns 201 with the initial prediction; 400 `INVALID_POLICY` lists invalid parameters |
| `GET /api/v1/sessions/{id}` | Session state and history, with the details of every decision and the stop explanation |
| `POST /api/v1/sessions/{id}/advance` | One decision: `ACQUIRED`, `PROVIDER_FAILED` or `STOPPED`, with its reason and details |
| `GET /api/v1/records?page=&size=&search=` | Records of the served split with their initial information only |
| `GET /api/v1/sessions?page=&size=&policyId=&scenarioId=&status=&recordId=&search=` | Stored sessions, newest first; `recordId` matches one record exactly, `search` keeps record IDs that contain it (as in `/records`) |
| `POST /api/v1/experiments` | Start a batch run (records, policies, scenarios, replicates); 409 `EXPERIMENT_IN_PROGRESS` while another runs |
| `POST /api/v1/experiments/preview` | Validate the same request and return its exact unit count (per scenario) and configuration hash, without starting a run |
| `GET /api/v1/experiments[/{id}]`, `POST /{id}/cancel`, `POST /{id}/resume` | Runs, their progress and evaluation state (`evaluationStatus`, `evaluationNote`); cancel or resume |
| `GET /api/v1/experiments/{id}/summary`, `/results`, `/export?format=csv` or `json` | Aggregates, unit results and exports (no feature values or labels) |
| `GET /api/v1/experiments/{id}/evaluation`; `PUT` by the evaluator | Label-based metrics computed offline (aggregates only; per-record values and test runs are refused) |
| `GET /actuator/health` | Health check |

Every session runs with one scenario, chosen when it is created and stored with it as a snapshot, so later
changes to the catalog do not change how the session is continued or explained. A simulated provider
call takes the scenario latency plus reproducible jitter; if that exceeds the provider's timeout, the
call is a failed step of type `TIMEOUT`: it is charged the timeout, costs nothing, reveals nothing and is
not retried. Other failed calls have type `FAILURE`. Simulated time is recorded, never waited for, and is
separate from the real HTTP timeouts to the ML service (1 s connect, 3 s read), which leave the session
unchanged.

Policies:

| Policy | Behavior |
|---|---|
| `ADAPTIVE` | Asks the ML service for the expected information gain of each feasible provider and acquires the one with the highest positive score `s·EIG − λ_cost·s·cost − λ_time·latency`, where `s = (1 − failure rate)·(1 − timeout probability)` and the latency is the mean simulated time of a call in seconds, capped at the timeout (without timeouts and jitter: `(1 − f)·EIG − λ_cost·(1 − f)·cost − λ_time·latency`); stops with `INSUFFICIENT_EXPECTED_BENEFIT` when no score is positive. Parameters in `../config/policies/adaptive-v1.json` |
| `FULL_ACQUISITION` | Reference: every available provider, in configuration order |
| `FIXED_ORDER` | Providers in configuration order (with a budget it differs from full acquisition) |
| `STATIC_IMPORTANCE` | Providers in a fixed order of importance from validation results (`../config/policies/static-importance-v1.json`); preset `REPAYMENT_FIRST` = one call |
| `COST_FIRST`, `LATENCY_FIRST` | Cheapest, or fastest (expected charged time), feasible provider first |
| `RANDOM` | A reproducible random order per session |
| `SIMPLE_THRESHOLD` | Next provider of the importance order while the prediction's entropy is above `entropyThresholdBits`; stops with `CONFIDENT_ENOUGH` |
| `INITIAL_ONLY` | Never acquires (lower reference); stops with `INITIAL_INFORMATION_ONLY` |

Any policy can run with a **budget** (attempts, cost, simulated time). The orchestrator enforces it for every policy
alike: providers that could exceed it are not offered, and the session stops with `BUDGET_EXHAUSTED` when none
fits. Each session stores its complete policy configuration. Details: `../docs/decisions/003-comparison-strategies-and-budgets.md`.

Every decision stores, for each provider, its characteristics, whether it could be chosen and, for
`ADAPTIVE`, its estimate, price and score, together with the policy version and parameters.

Errors are returned as `{"error": "...", "message": "..."}`; the
codes are listed in the architecture document.

## Configuration

Settings are in `src/main/resources/application.yaml`; each can be overridden by an environment
variable:

| Variable | Default | Meaning |
|---|---|---|
| `POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | `localhost`, `5432`, `acquisition`, `acquisition`, `acquisition` | Database connection |
| `FEATURE_CONFIG` | `../config/feature-groups.json` | Shared feature grouping |
| `DEFAULT_SCENARIO` | `default-v1` | Catalog scenario of sessions that do not choose one (must be selectable) |
| `ADAPTIVE_POLICY_CONFIG` | `../config/policies/adaptive-v1.json` | Parameters of the adaptive policy |
| `STATIC_IMPORTANCE_CONFIG` | `../config/policies/static-importance-v1.json` | Provider order of the static importance policy |
| `DATASET_FEATURES_DIR` | `../data/features` | Folder with the label-free `<split>.csv` files |
| `DATASET_ACCESS_MODE` | `DEVELOPMENT` | `DEVELOPMENT` serves validation records; `FINAL_EVALUATION` serves test records and requires the Spring profile `final-evaluation` |
| `ML_SERVICE_URL` | `http://localhost:8000` | ML service address |
| `EXPERIMENT_THREADS`, `EXPERIMENT_BATCH_SIZE`, `EXPERIMENT_MAX_UNITS` | `4`, `500`, `5000000` | Experiment runner: parallel units, units stored per batch, largest run |
| `CODE_VERSION` | `not-set` | Code version stored with every run, e.g. `CODE_VERSION=$(git rev-parse --short HEAD)` |

The application stops at startup if the feature configuration, the adaptive policy settings or
the feature file is invalid, if the default scenario is not in the catalog, or if the access mode
and profile do not match. It always runs in UTC.

## Code structure

Packages under `src/main/java/edu/auk/acquisition`:

| Package | Content |
|---|---|
| `api` | REST controllers, request and response types, error handling |
| `session` | `SessionService`, `AcquisitionOrchestrator`, `InitialInformationLoader`, session model |
| `policy` | `AcquisitionPolicy`, `AcquisitionContext`, `AcquisitionDecision`, `DecisionDetails`, `PolicyCatalog` (presets and configurations), `Budget`, `AdaptivePolicy` and the comparison strategies |
| `provider` | `InformationProvider`, `ProviderRegistry`, `ProviderExecutor` |
| `provider.simulated` | `SimulatedProvider` |
| `scenario` | `ProviderScenario`, `ProviderSettings` (timeout and jitter), `ScenarioCatalog` (presets and custom scenarios), validation |
| `prediction` | `PredictionClient` (prediction and value estimates) and its HTTP implementation |
| `dataset` | `RestrictedRecordReader`, dataset access modes |
| `feature` | `FeatureConfiguration`, `ObservedFeatures` |
| `experiment` | `ExperimentService` (validation, lifecycle), `ExperimentRunner` (units through the session service and orchestrator), run cache |
| `persistence` | `JdbcSessionRepository`, `JdbcScenarioRepository`, `JdbcExperimentRepository` (SQL with `JdbcClient`) |
| `config` | Application properties, clock |

Database migrations are in `src/main/resources/db/migration` (Flyway).

## Tests

```powershell
.\mvnw test
```

Docker must be running: database tests start a real PostgreSQL 18 with Testcontainers. Test data
comes from small fixture files in `src/test/resources`, so the tests do not need the prepared
dataset. Tests that compare against the real prepared data run only when it exists.

The ML service contract tests run only when the service is up:

```powershell
$env:ML_SERVICE_URL = "http://localhost:8000"; .\mvnw test -Dtest=MlServiceContractTest
```

`ArchitectureTest` checks the package dependency rules on every build.

## Docker image

`Dockerfile` builds the application with the Maven Wrapper and runs it on a Java 25 runtime image
as a non-root user. It is used by the `app` profile of `../compose.yaml`, which mounts only the
configuration (feature grouping, policy settings) and `data/features/validation.csv`,
read-only.
