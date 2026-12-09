# 005 — Validation study: configurations, scenarios, comparisons and reporting

**Status:** design accepted by the project owner on December 9, 2026; runs approved and completed the
same day; results and interpretation accepted the same day.
**Scope:** the main comparison on the validation split. It compares the adaptive configuration
selected in decision 004 with full acquisition and simpler strategies (decision 003) across 21
provider scenarios. The design was fixed before any of its runs. The study uses the validation split
only, so it is not a held-out assessment; the test split is evaluated once, after the freeze.

## Configurations (28)

| Family | Configurations |
|---|---|
| References | `FULL_ACQUISITION` (no budget); `INITIAL_ONLY` |
| Static importance | repayment first (`maxAttempts = 1`); `maxAttempts = 2` |
| Fixed order | `maxAttempts = 1`, `2` |
| Cost first | `maxAttempts = 1`, `2`; `maxCost = 2` |
| Latency first | `maxAttempts = 1`, `2`; `maxSimulatedMs = 400` |
| Random (seed 1) | `maxAttempts = 1`, `2` (the same order per record and replicate; the budget decides how far it is followed) |
| Simple threshold | `h` ∈ {0.5, 0.6, 0.65, 0.7, 0.8, 0.9} bits (0.65 added by the cost check below) |
| Adaptive (`adaptive-v1`, K = 200, time weight 0.005) | cost weight ∈ {0, 0.0025, 0.005, 0.01, 0.02, 0.04, 0.08}; the selected configuration (cost weight 0.005) with `maxAttempts = 1` |

The budgets `maxCost = 2` and `maxSimulatedMs = 400` are predefined synthetic operating points, not
calibrated service limits. In `default-v1` they behave like `maxAttempts = 2`. The selected adaptive
configuration stays fixed. The other cost weights are points on the trade-off curve, not candidates to
replace it. Configurations that behave identically in a scenario stay in the matrix and are reported
as one group (decision 003).

## Scenarios and runs

There are 21 scenarios: the four original ones and the 17 matrix presets. Deterministic scenarios have
one replicate, except for `RANDOM`. The six stochastic scenarios (`unreliable-v1`, the three
Repayment-failure presets and the two timeout presets) have R = 5 replicates for every configuration.
That gives 162,000 units per deterministic scenario and 630,000 per stochastic one. The scenarios are
run in eight groups, one run at a time, each evaluated automatically. Before each run, the repository must be at a committed state that the backend reports as its code version. After each run, the units, configurations, scenarios, versions and the completeness of the evaluation are checked. Execution stops at the first problem:

| Run | Scenarios | Units |
|---|---|---|
| original | `default-v1`, `costly-repayment-v1`, `repayment-unavailable-v1`, `unreliable-v1` | 1,116,000 |
| cost | `repayment-cost-2/5/20-v1`, `payment-cost-5-v1` | 648,000 |
| latency | `repayment-latency-1s/3s/10s-v1` | 486,000 |
| availability | `billing-unavailable-v1`, `payment-unavailable-v1`, `only-billing-available-v1` | 486,000 |
| reliability (a) | `repayment-failure-10-v1`, `repayment-failure-30-v1` | 1,260,000 |
| reliability (b) | `repayment-failure-50-v1` | 630,000 |
| timeouts | `repayment-timeouts-v1`, `payment-timeouts-v1` | 1,260,000 |
| combined | `slow-expensive-repayment-v1`, `cheap-alternatives-v1` | 324,000 |
| Total | | 6,210,000 |

The backend's preview of each run request (`POST /api/v1/experiments/preview`) gives the
authoritative unit count before a run is started.

**More replicates.** After each run, for the selected adaptive configuration and unbudgeted full
acquisition, the standard error over replicates (replicate SD / √R) is compared with a quarter of the
bootstrap interval's half-width, for ROC-AUC and log loss. Where it is larger, the scenario is run
again on its own with R = 10 for every configuration:
- replicates 1–5 keep their simulated outcomes;
- the R = 10 run replaces the R = 5 run in all tables;
- the R = 5 run is kept as superseded provenance;
- the choice never depends on which results look better.

**Matching the simple threshold.** Before any label-based result of the study is looked at, a cost-only
run (the selected adaptive configuration and the thresholds, `default-v1`) checks that some threshold
has a mean cost within ±0.1 units of the selected configuration's (about 1.41). If none does, one
threshold at a time is added and costed, until one is close enough or nothing more can be proposed:
- between the two neighboring thresholds whose costs lie on both sides, the midpoint, but not when
  they are less than 0.0125 apart;
- if every cost is too high, the next value above the grid, in steps of 0.05;
- if every cost is too low, the next value below the grid, in steps of 0.05;
- always within [0.05, 0.95].

The check runs are a calibration step on validation, not evidence of the study. Only their operational
summary (mean cost) is read. They are kept out of the automatic evaluation: the evaluator is paused
while they run, and an evaluation record stating why is stored instead. Every step is recorded in
`experiments/validation/study.json`, with its run IDs, versions, configurations, costs and decision.

**Result of the check (December 9, 2026):**
- Run `b80dcf70-bd3c-4f73-8573-63868eb3b38a` (code `632e5c6`) costed the initial grid. The mean cost
  in `default-v1` was:

  | Configuration | Mean cost |
  |---|---|
  | selected adaptive | 1.409 |
  | h = 0.5 | 2.090 |
  | h = 0.6 | 1.656 |
  | h = 0.7 | 1.226 |
  | h = 0.8 | 0.737 |
  | h = 0.9 | 0.285 |

- No threshold was within 0.1, so the midpoint of 0.6 and 0.7 was added.
- Run `dd29117e-5825-499f-b99f-2b643c748b80` costed it: h = 0.65 has a mean cost of 1.423. The
  adaptive cost was the same, 1.409.
- The matched threshold is h = 0.65, with a cost difference of +0.014. Every step is recorded in the
  study file.

The matched threshold has the smallest absolute cost difference in `default-v1` (ties: the smaller
h). It is used in every scenario, and the actual cost differences are reported. If the cost
difference in `default-v1` exceeds 0.1, this is called the closest-cost comparison. Added thresholds
become part of the matrix and of the later freeze.

## Comparisons

The primary comparisons are fixed before any study result. Each is made in every scenario, with paired
95% intervals for ROC-AUC, log loss, mean cost and mean simulated time; PR-AUC and Brier score are
complementary:
1. selected adaptive against unbudgeted `FULL_ACQUISITION`, with the quality criterion of
   decision 004;
2. selected adaptive against repayment first;
3. selected adaptive against simple threshold at the threshold matched in `default-v1`.

The quality criterion applies only to comparison 1; comparisons 2 and 3 are not superiority tests.
The selected configuration with `maxAttempts = 1` against repayment first is a secondary
**equal attempt-budget** comparison, not an equal-cost one. The attempts, acquisitions, cost, time
and quality of both are reported.

Intervals use the evaluator's paired bootstrap. No claim of statistical significance is made from the
many unadjusted comparisons. In scenarios where a provider is unavailable, fails or times out,
`FULL_ACQUISITION` calls every feasible provider; it is not an oracle with every feature group.
Preserving quality is claimed for `default-v1` (primary) and for all 21 scenarios only if the criterion
holds in every one. Results where repayment first or another baseline is equal or better are reported
as prominently as the others.

## Reporting

Generated from the stored runs by `ml_service.analysis.study_report` into `experiments/validation/`:
- tables (CSV and JSON):
  - every configuration in every scenario, with intervals and differences from full acquisition;
  - the primary and secondary comparisons;
  - provider use and stop reasons;
  - real processing time, always kept apart from simulated provider time;
  - groups of identical behavior;
  - variation between replicates;
  - Pareto fronts;
  - subgroups;
- quality–cost and quality–time figures (SVG);
- provenance: run IDs, configuration hashes, the code versions of the runs and of the analysis, the
  label file checksum, the evaluator version and the bootstrap settings.

Only aggregates are committed: no per-record predictions, labels, record-level losses or database
dumps.

**Subgroups** are descriptive, not causal, and never used to retune a strategy. A record belongs to the
same group for every strategy compared (selected adaptive, full acquisition, repayment first and the
matched threshold):
- in every scenario:
  - the quintile of initial uncertainty, the binary entropy of the initial prediction;
  - the provider the selected adaptive configuration calls first, or "none" if it stops at once. It is
    decided before any outcome, so it is the same in every replicate;
  - the provider with the highest expected information gain at that first decision, among the providers
    the policy estimated (unavailable or infeasible providers are not estimated; ties go to the provider
    earlier in the configuration order, as in the policy). Every unit stores these estimates with its
    result. This grouping is kept apart from the previous one, because the call also depends on prices,
    reliability and the stopping rule;
- in deterministic scenarios only:
  - the selected configuration's whole path;
  - whether its path equals repayment first's.

Label-based metrics are given only for groups of at least 100 records. Smaller groups show their size
and resource use only. ROC-AUC and PR-AUC are omitted for groups with one outcome class. Estimates
from groups with fewer than 20 records of either class are flagged as unstable.

## Results (validation split, December 9, 2026)

**Runs and checks.** Code `cc8b2df`, model `mask-hgb-fg-2-d17dd85b`, value reference
`ref-fg-2-60c26635`, `fg-2`, all 4,500 validation records.
- All eight runs passed the checks: 6,210,000 units, no failed unit, and a complete evaluation for
  each. The run IDs are listed in `experiments/validation/study.json` and `provenance.json`.
- The replicate rule did not trigger in any of the six stochastic scenarios. The largest standard
  error over replicates was 0.0018, against limits of about 0.004.
- The runs took 101 minutes, about 2 hours including evaluation, and added 3.5 GB to the database.

**Quality criterion** (selected adaptive configuration against `FULL_ACQUISITION`): met in 19 of the
21 scenarios, including `default-v1`. It is not met in:
- `only-billing-available-v1`: ROC-AUC −0.0080 [−0.0134, −0.0029]. The policy buys the only, weak
  provider for 26% of records.
- `repayment-cost-20-v1`: ROC-AUC −0.0084 [−0.0158, −0.0005]; log loss +0.0055 [+0.0001, +0.0112]. The
  cost is 9.36 against 22.00.

In `default-v1`, the mean cost is 1.41 against 3.00, and the simulated time 282 ms against 600 ms.

**Against repayment first** (ROC-AUC difference, paired 95% interval):
- **Better** in the five scenarios where Repayment History is unreliable or missing:
  - `repayment-failure-30-v1`: +0.0075;
  - `repayment-failure-50-v1`: +0.0146;
  - `repayment-timeouts-v1`: +0.0146;
  - `repayment-unavailable-v1`: +0.0081;
  - `unreliable-v1`: +0.0119.

  In all five, the adaptive policy uses more resources: 0.26–0.85 cost units more.
- **Worse** where the provider is expensive, slow or alone, while using fewer resources:
  - `repayment-cost-20-v1`: −0.0103, with 10.6 units less cost;
  - `repayment-latency-10s-v1`: −0.0061, with 2.7 s less time;
  - `only-billing-available-v1`: −0.0080, with 0.74 units less cost.
- **No difference shown** in the other 13 scenarios. In most of them repayment first is cheaper; in
  `default-v1` by 0.41 units.

**Against simple threshold at h = 0.65** (cost-matched in `default-v1`, where the cost difference is
−0.01 [−0.05, +0.02]):
- better in 19 scenarios, by +0.010 to +0.024 ROC-AUC;
- no difference in `repayment-unavailable-v1`;
- worse in `only-billing-available-v1` (−0.0096).

**Equal attempt budget** (selected configuration with one call, against repayment first): no
scenario shows a ROC-AUC gain. Repayment first is better in seven scenarios where Repayment History is
expensive, slow or alone; there the budgeted adaptive policy spends less.

**Context.** In this model, acquiring Repayment History alone gives a slightly higher ROC-AUC (0.7738)
than acquiring all three groups (0.7719), as in decision 001. Repayment first is therefore a very
strong baseline, and full acquisition is not an upper bound on quality. In `default-v1`, repayment
first, fixed order, cost first and latency first with one call behave identically.

**Subgroups** (descriptive):
- In `default-v1`, Repayment History has the highest expected information gain for 3,941 records.
  The policy calls it first for 3,940; for 525 it calls Payment History first, and for 8 it stops at
  once.
- Where its path differs from repayment first's, the adaptive policy:
  - gains in `repayment-unavailable-v1`: +0.029 ROC-AUC on 1,650 records;
  - loses in `repayment-cost-20-v1`: −0.015 on 3,365 records, at 5.8 units against 20.

**Interpretation** (accepted with the results by the project owner, December 9, 2026):
- **Not meeting the criterion is not proof of a large loss.** In both scenarios where the criterion
  is not met, the point-estimate ROC-AUC loss is below 0.01, but the interval extends below −0.01. So
  quality preservation is not demonstrated there; this is not evidence that the true loss exceeds 0.01.
- **19 of 21 is not a probability.** The scenarios are a predefined synthetic matrix, not a sample of
  real provider environments, so 19 of 21 is not an estimate of how often the policy would work in
  practice.
- **No general advantage over repayment first.** In `default-v1`, repayment first matches the
  selected configuration's ROC-AUC (difference −0.0003 [−0.0045, +0.0035]) at lower cost (1.00
  against 1.41) and lower simulated time, and dominates it on the point-estimate quality–cost and
  quality–time fronts.
  - The adaptive policy's advantage is conditional: it helps where Repayment History is unavailable,
    unreliable or times out, at extra cost.
  - It gives up quality for resources where that provider is very expensive or slow, or only Billing
    is available.
- **Sequential acquisition matters more than the first choice.** With a one-call budget, the adaptive
  policy shows no gain over repayment first. This suggests that its resilience to provider failures
  comes largely from continuing with other providers, not from a better first choice alone.
- **Simple threshold: matched cost only in `default-v1`.** There, the adaptive policy is better at a
  closely matched cost (+0.0227 [+0.0131, +0.0325]). In the other scenarios the costs differ and are
  reported as they are.
- **Exploratory comparisons.** The per-scenario comparisons use nominal 95% intervals without
  adjustment for multiplicity. They are exploratory, not a controlled family of superiority tests.
- **Descriptive tables.** The point-estimate Pareto fronts are descriptive, not uncertainty-aware
  evidence. The subgroup and path analyses are descriptive, not causal.
- **Limitations:** synthetic scenarios, one dataset and one deployed model, selection and evaluation
  on the validation split, the limits of the EIG estimator, and no test-split evidence yet.

**Notes.** The per-unit real processing time in the tables includes the run's shared cache, so it is
not comparable between configurations. Real performance is measured separately. All results are on the
validation split, so they are not a held-out assessment.

## After the study

The test stage evaluates the same final matrix (the 28 configurations) in
all 21 scenarios, in the same eight runs. R = 5 is fixed: five replicates for every configuration in
the six stochastic scenarios and for `RANDOM` everywhere, one for the other configurations in
deterministic scenarios. Neither R nor the matrix changes after test results are seen. Nothing is selected, dropped or retuned because of the study's results. Because the
test campaign also runs as several runs, its freeze manifest must list every authorized run, check
coverage, allow each run to be evaluated once, and mark any documented rerun as a rerun (WP-I).

## Reproducing

```bash
cd ml-service
python -m ml_service.analysis.study_matrix plan --preview          # runs, scenarios and units
python -m ml_service.analysis.study_matrix threshold-check --submit --confirm
python -m ml_service.analysis.study_matrix threshold-result --run <id>
python -m ml_service.analysis.study_runner execute --confirm       # every run in order, checked, stops at a problem
python -m ml_service.analysis.study_matrix replicate-check --run <id>
python -m ml_service.analysis.study_report
```
