# 004 — Offline evaluation and the selection of the adaptive configuration

**Status:** accepted, December 9, 2026. The selection results will be added when the validation
runs are evaluated.
**Scope:** how experiment runs are evaluated, when a strategy is said to maintain predictive
quality, and the fixed procedure that chooses the final settings of the adaptive policy (K,
`costWeightBitsPerUnit`, `latencyWeightBitsPerSecond`) from validation runs. The procedure was fixed
before any of its results were examined. The test split is not used; it is evaluated once, after the
configuration is frozen.

## Evaluation of a run

- **Unit:** one record, one policy configuration, one scenario and one replicate. Every validation
  run uses all 4,500 validation records. Deterministic scenarios have one replicate; stochastic
  scenarios (failures, timeouts, jitter) have five, with seeds derived from the scenario seed and the
  replicate (common random numbers: the same record and replicate get the same provider outcomes
  under every configuration).
- **Metrics** of the final probability (positive class: default): ROC-AUC, PR-AUC (average
  precision), log loss in nats and Brier score; and the mean charged cost, simulated time, attempts,
  acquisitions, failures and timeouts per record. Every metric is computed within a replicate over all
  records and then averaged over replicates; records are never pooled across replicates.
- **Intervals:** paired bootstrap over records, 2,000 samples, 95% percentile intervals. One bootstrap
  sample is one set of record weights used for every configuration, scenario and replicate of the
  run, so differences are paired by record and by simulated outcome, and all replicates of a record
  move together. A configuration with one replicate is compared with every replicate of the other.
- **Completeness:** only completed runs whose every unit succeeded are evaluated or compared; a
  missing or failed unit is never skipped silently.
- **Labels:** the evaluator reads only the label file of the validation split (ID and label). The
  backend and the stored results never contain labels; stored evaluations hold aggregates only.

## Quality criterion

A configuration **maintains quality** in a scenario if, against `FULL_ACQUISITION` without a budget
in the same run and scenario, the lower end of the 95% interval of the ROC-AUC difference is above
−0.01 **and** the upper end of the interval of the log-loss difference is below +0.01 nats. The
margins are not changed after results are seen. The primary claim is the criterion in `default-v1`;
other scenarios are reported separately and named where the criterion fails.

## Practical equivalence

Margins, chosen as research conventions (not measured properties of the providers):

| Metric | Margin |
|---|---|
| Mean cost | 0.05 units or 5% of the reference value, whichever is larger |
| Mean simulated time | 20 ms or 5% of the reference value, whichever is larger |
| ROC-AUC | 0.005 |
| Log loss | 0.005 nats |

Two configurations are **practically equal** on a metric if the 95% interval of their paired
difference lies entirely within ± the margin. The relative margin uses the value of the comparison's
reference configuration as the denominator (absolute margin only if that value is 0). Failing to show
equality is not read as evidence that one configuration is better.

**Decision agreement** between two configurations in a scenario is the share of units whose whole
acquisition path is identical: the same providers in the same order with the same outcomes, and the
same stop reason.

## Validation runs

Every run includes `FULL_ACQUISITION` without a budget, so each comparison is made within one run
(same records, scenario snapshots, replicates, model, value reference, feature configuration and code
version).

| Run | Adaptive configurations | Scenarios | Units |
|---|---|---|---|
| F1 (sensitivity: K and cost weight) | K ∈ {25, 50, 100, 200} × cost weight ∈ {0, 0.0025, 0.005, 0.01, 0.02, 0.04, 0.08}, time weight 0.005 | `default-v1`, `costly-repayment-v1`, `repayment-unavailable-v1` | 391,500 |
| F2 (sensitivity: time weight) | time weight ∈ {0, 0.005, 0.02, 0.05} × cost weight ∈ {0.0025, 0.01, 0.04}, K = 100 | `default-v1`, `repayment-latency-1s-v1`, `-3s-v1`, `-10s-v1` | 234,000 |
| F3 (common scenarios) | the 16 distinct weight pairs of F1 and F2 at the selected K | `default-v1`, `costly-repayment-v1`, `repayment-unavailable-v1`, the three latency scenarios, `repayment-failure-30-v1`, `repayment-timeouts-v1` | 1,224,000 |

F1 and F2 are sensitivity and screening runs. F3 compares every candidate on the same scenarios; it
uses the same validation split, so it is not an independent confirmation. Only the frozen test
evaluation is a held-out assessment. An earlier F1 run, started before this procedure was fixed and
without the reference configuration, was cancelled; it was never evaluated and is not used.

## Selection procedure

1. **K (F1).** K = 200 is a stability reference, not a more accurate estimator: a larger K uses more
   distant neighbors. A K satisfies the plateau criterion if, against every larger tested K, it is
   practically equal in ROC-AUC, log loss, cost and simulated time and has a decision agreement of at
   least 95%, for every cost weight and in every F1 scenario. The smallest such K is selected; if no
   K below 200 satisfies it, K = 200. Results for all K are reported, with the estimator's runtime per
   K and the stability of the expected information gain across K. If K = 200 turns out to give a
   clearly worse trade-off than a smaller K, a revised rule is proposed for approval rather than
   applied silently.
2. **Candidates (F3).** The 16 weight pairs at the selected K.
3. **Eligibility and robustness.** A candidate is eligible if it meets the quality criterion in
   `default-v1`. Eligible candidates are grouped by the number of F3 scenarios in which the criterion
   fails (0 = robust); groups with fewer failures rank first, and failing scenarios are reported.
4. **Ranking within a group.** Practical equivalence is not transitive, so each set is defined
   against one fixed reference:
   1. the cost reference is the candidate with the lowest mean cost in `default-v1`; the cost set is
      every candidate practically equal to it in cost;
   2. within the cost set, the time reference is the candidate with the lowest mean simulated time
      averaged over the three latency scenarios; the time set is every candidate of the cost set
      practically equal to it;
   3. within the time set, the candidates practically equal in log loss to the one with the lowest log
      loss, then those practically equal in ROC-AUC to the one with the highest ROC-AUC, in
      `default-v1`, remain;
   4. of these, the one with the smallest cost weight, then time weight, then configuration key is
      chosen.

   Ties in point estimates are broken by the configuration key, so the result does not depend on the
   order in which candidates are listed. The ranking repeats the rule on the remaining candidates;
   the first is selected and the next ones are the runners-up. Quality is a constraint, not a target:
   with practically equal quality, a clearly cheaper configuration wins, and a small ROC-AUC gain
   never outweighs a higher cost. Latency is the second resource objective.
5. **No eligible candidate.** The margins are not relaxed. The candidate with the smallest ROC-AUC
   loss against `FULL_ACQUISITION` in `default-v1` is selected (ties: smaller log-loss difference,
   then lower cost), the report states that quality preservation was not demonstrated, and it names
   the cheapest candidate within ROC-AUC losses of 0.01, 0.02 and 0.05.
6. **Reporting.** For every candidate and scenario: the metrics, the differences from
   `FULL_ACQUISITION` with intervals, the quality criterion, and the quality–cost and quality–time
   Pareto fronts, so the selection never hides a useful alternative.
7. **Estimator and stopping rule.** `knn-eig-v1` and the current stopping rule are kept unless the
   diagnostics show a specific defect. A revision would be a new version, evaluated by the same
   procedure, with `adaptive-v1` kept reproducible.

The selected configuration is approved by the project owner before the main study uses it.

## Reproducing

```bash
cd ml-service
python -m ml_service.analysis.adaptive_diagnostics          # estimator diagnostics and runtime per K
python -m ml_service.analysis.select_adaptive sensitivity --run <F1 or F2 run id>
python -m ml_service.analysis.select_adaptive select-k --f1 <F1 run id>
python -m ml_service.analysis.select_adaptive f3-request --k <K> --submit
python -m ml_service.analysis.select_adaptive select --f3 <F3 run id> --k <K>
```

The results are written to `ml-service/artifacts/analysis/`. The commands need the backend with the
completed runs and `data/labels/validation.csv` (`python -m ml_service.data.prepare`).
