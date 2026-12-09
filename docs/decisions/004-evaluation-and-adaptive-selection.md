# 004 — Offline evaluation and the selection of the adaptive configuration

**Status:** accepted, December 9, 2026. Results added and the selected configuration approved by the
project owner on December 9, 2026 (see "Results").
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

## Results (validation split)

All runs used all 4,500 validation records, code version `2fa8bf4`, model `mask-hgb-fg-2-d17dd85b`,
value reference `ref-fg-2-60c26635` and feature configuration `fg-2`. Every run completed with no
failed unit and was evaluated with the paired bootstrap above.

| Run | Run ID | Units |
|---|---|---|
| F1 | `6b385902-cfdd-44f0-99c8-b97872034a16` | 391,500 |
| F2 | `d11a00ec-47e3-40a4-a9c8-148e3a6ff9a2` | 234,000 |
| F3 (K = 200) | `0d1420d1-5d10-491f-a93b-3742ecb2f8b4` | 1,224,000 |

**Selected configuration:**
`ADAPTIVE@adaptive-v1[costWeightBitsPerUnit=0.005,latencyWeightBitsPerSecond=0.005,sampleSize=200]`, with
`knn-eig-v1` and the existing stopping rule. These are now the defaults in
`config/policies/adaptive-v1.json`. Sessions stored before configurations were kept get the
configuration they ran with (migration `V11`), so the new defaults do not change them.

**K.** No K below 200 met the plateau criterion, so K = 200 was selected by the fallback, not because
a larger K gives a more accurate estimate. The criterion failed mainly on decision agreement: K = 100
against K = 200 agreed on 79–99.8% of units, and on less than 95% in 16 of the 21 cells. Most of the
disagreements were near-ties in the order of Billing and Payment History. Between K = 100 and K = 200,
practical equality was not shown in 3 of 21 cells for ROC-AUC, 1 for log loss, 0 for simulated time
and 3 for cost. Where cost differed, the smaller K was slightly cheaper: at most 0.37 units, in
`costly-repayment-v1`. Smaller K values (25, 50) differed more. The median
estimator time per call was 12.9 ms at K = 25 and 13.5 ms at K = 200. The 95% agreement requirement
is strict, because any change in provider order counts as a disagreement.

**Quality and resources of the selected configuration**, against `FULL_ACQUISITION` in the same run
(F3), with 95% intervals:

| Scenario | ROC-AUC difference | Log-loss difference (nats) | Mean cost (full) | Mean simulated ms (full) |
|---|---|---|---|---|
| `default-v1` | +0.0017 [−0.0025, +0.0059] | −0.0021 [−0.0048, +0.0003] | 1.41 (3.00) | 282 (600) |
| `costly-repayment-v1` | −0.0025 [−0.0074, +0.0024] | −0.0008 [−0.0040, +0.0022] | 7.93 (12.00) | 267 (600) |
| `repayment-unavailable-v1` | −0.0032 [−0.0070, +0.0007] | +0.0006 [−0.0013, +0.0024] | 1.26 (2.00) | 253 (400) |
| `repayment-latency-1s-v1` | +0.0005 [−0.0038, +0.0049] | −0.0016 [−0.0043, +0.0010] | 1.38 (3.00) | 1,006 (1,400) |
| `repayment-latency-3s-v1` | +0.0001 [−0.0042, +0.0046] | −0.0016 [−0.0044, +0.0009] | 1.36 (3.00) | 2,662 (3,400) |
| `repayment-latency-10s-v1` | −0.0042 [−0.0093, +0.0009] | +0.0001 [−0.0032, +0.0033] | 1.34 (3.00) | 7,308 (10,400) |
| `repayment-failure-30-v1` | +0.0009 [−0.0027, +0.0045] | −0.0017 [−0.0039, +0.0003] | 1.37 (2.70) | 331 (600) |
| `repayment-timeouts-v1` | −0.0015 [−0.0049, +0.0020] | −0.0001 [−0.0021, +0.0017] | 1.33 (2.50) | 970 (1,299) |

The quality criterion holds in all eight F3 scenarios. In `default-v1` the configuration uses about
53% less cost and simulated time than full acquisition. The margin is thinnest in
`repayment-latency-10s-v1` (lower bound −0.0093, against the limit of −0.01). In scenarios where a
provider is unavailable, fails or times out, `FULL_ACQUISITION` means calling every feasible provider,
not having every feature group.

**Runners-up.** Only 4 of the 16 candidates meet the criterion in all eight scenarios. The other three
cost more in `default-v1`:

| Cost weight | Time weight | Mean cost in `default-v1` |
|---|---|---|
| 0.0025 | 0.005 | 1.79 |
| 0.0025 | 0 | 2.02 |
| 0 | 0.005 | 2.51 |

**Trade-off.** Ten candidates meet the criterion in `default-v1` but fail it in at least one other F3
scenario. Their mean cost in `default-v1` is 0.71–1.36, so the selected configuration (1.41) costs up
to about twice as much as the cheapest of them. Those with a higher cost weight fail mainly in
`costly-repayment-v1` and `repayment-unavailable-v1`, where the price stops the policy from buying
Repayment History, or from buying anything; those with a higher time weight fail in the latency
scenarios. This is the cost of ranking robustness first, as the procedure does.
The two candidates with the highest weights (0.04 / 0.05 and 0.08 / 0.005) fail the criterion even in
`default-v1`. A time weight of 0.02 or more makes the policy skip a slow Repayment History and lose
0.04–0.09 ROC-AUC in the latency scenarios (F2). The selected configuration is the result of this
procedure on these candidates; it is not shown to be optimal in general.

**Diagnostics** (all validation records, K = 100; diagnostic only):
- Mean EIG and mean realized log-loss reduction agree for Repayment History in the initial state
  (0.086 and 0.083 bits). This is agreement of averages, not proof of accurate estimates per record.
- After Repayment History is acquired, the mean EIG of Billing and Payment History is slightly
  positive (0.002–0.005 bits), while their measured mean log-loss reduction is slightly negative
  (−0.001 to −0.004 bits).
- A pair of providers would have been worth its price in only 2–17 of the one-step stops per state.

No specific defect was found, so the estimator and the stopping rule are unchanged. The calibration
figures were measured at K = 100; the selected K is 200.

**Limitations.**
- The selection, F1–F3 and the robustness result all use the validation split. They show robustness
  in these eight scenarios, not in every scenario of the main study and not on the test split.
- The comparison with simpler strategies such as repayment first is part of the main study. These
  results make no claim that the adaptive policy is better than them.
- The margins are research conventions fixed before the results were seen.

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
