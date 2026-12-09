"""Paired comparisons between configurations, on synthetic runs whose answer is known."""

import numpy as np
import pytest

from ml_service.evaluation.compare import MARGINS, Difference, Margin, RunComparison
from ml_service.evaluation.evaluate import EvaluationError

N = 400
RECORDS = [str(i) for i in range(1, N + 1)]
LABELS = {r: int(i % 3 == 0) for i, r in enumerate(RECORDS)}
RNG = np.random.default_rng(7)
BASE = {r: float(np.clip((0.65 if LABELS[r] else 0.3) + RNG.normal(0, 0.15), 0.02, 0.98)) for r in RECORDS}
TINY = {r: float(RNG.uniform(-0.0005, 0.0005)) for r in RECORDS}
NOISE = {r: float(RNG.normal(0, 0.25)) for r in RECORDS}
COIN = {r: int(RNG.integers(0, 2)) for r in RECORDS}
JUNK = {r: float(RNG.uniform(0.05, 0.95)) for r in RECORDS}

FULL, SAME, WORSE, UNSURE, SHIFTED = range(5)


def unit(policy, scenario, record, replicate, probability, cost, path, ms=None):
    return {"policyIndex": policy, "scenarioIndex": scenario, "recordId": record, "replicate": replicate,
            "status": "OK", "finalProbability": probability, "totalCost": cost,
            "simulatedMs": 200 * len(path) if ms is None else ms, "attempts": len(path),
            "acquisitions": len(path), "failures": 0, "timeouts": 0, "stopReason": "S",
            "steps": [{"providerId": p, "outcome": "SUCCESS"} for p in path]}


def synthetic_run(split="validation", status="COMPLETED"):
    """Scenario 0 is deterministic; scenario 1 has two replicates for every configuration.

    SAME: practically the same predictions and cost as FULL.  WORSE: useless predictions, one
    provider.  UNSURE: noisy predictions and a cost of 0 or 6 per record (mean about 3): point
    differences near 0 but wide intervals.  SHIFTED: FULL's behavior with 0.02 more cost per unit.
    """
    policies = [{"index": i, "family": "ADAPTIVE", "budget": None, "key": k}
                for i, k in enumerate(["FULL", "SAME", "WORSE", "UNSURE", "SHIFTED"])]
    policies[0]["family"] = "FULL_ACQUISITION"
    run = {"id": "run-c", "status": status, "datasetSplit": split, "recordCount": N, "configHash": "h" * 64,
           "policies": policies,
           "scenarios": [{"index": 0, "scenario": {"version": "neutral-v1"}},
                         {"index": 1, "scenario": {"version": "noisy-v1"}}]}
    results = []
    for r in RECORDS:
        for s, replicates in ((0, 1), (1, 2)):
            for k in range(1, replicates + 1):
                p = float(np.clip(BASE[r] + 0.01 * s * k, 0.01, 0.99))
                results.append(unit(FULL, s, r, k, p, 3 + k, ["A", "B", "C"]))
                results.append(unit(SAME, s, r, k, p + TINY[r], 3 + k, ["A", "B", "C"]))
                results.append(unit(WORSE, s, r, k, JUNK[r], 1, ["A"] if COIN[r] else ["B"]))
                results.append(unit(UNSURE, s, r, k, float(np.clip(p + NOISE[r], 0.01, 0.99)), 6 * COIN[r] + k,
                                    ["A", "C"] if COIN[r] else ["A", "B", "C"]))
                results.append(unit(SHIFTED, s, r, k, p, 3 + k + 0.02, ["A", "B", "C"]))
    run["totalUnits"] = len(results)
    return run, results


@pytest.fixture(scope="module")
def comparison():
    run, results = synthetic_run()
    return RunComparison(run, results, LABELS, samples=400, seed=3)


def test_equivalent_configurations_are_practically_equal(comparison):
    for name in ("rocAuc", "logLoss", "cost", "simulatedMs"):
        assert comparison.practically_equal(SAME, FULL, [0], name), name
        assert comparison.practically_equal(SAME, FULL, [0, 1], name), name
    ok, detail = comparison.meets_quality_criterion(SAME, FULL, 0)
    assert ok and detail["rocAuc"]["low"] > -0.005


def test_clearly_different_configurations_are_not_equal(comparison):
    auc = comparison.difference(WORSE, FULL, [0], "rocAuc")
    assert auc.high < -0.1  # the whole interval is far below the margin
    cost = comparison.difference(WORSE, FULL, [0], "cost")
    assert cost.difference == pytest.approx(-3) and cost.low == pytest.approx(-3) and cost.high == pytest.approx(-3)
    for name in ("rocAuc", "logLoss", "cost", "simulatedMs"):
        assert not comparison.practically_equal(WORSE, FULL, [0], name), name
    ok, _ = comparison.meets_quality_criterion(WORSE, FULL, 0)
    assert not ok


def test_inconclusive_differences_are_neither_equal_nor_different(comparison):
    cost = comparison.difference(UNSURE, FULL, [0], "cost")
    width = MARGINS["cost"].width(comparison.metric(FULL, [0], "cost"))
    assert abs(cost.difference) < 0.5  # the point estimate alone would not separate them
    assert cost.low < -width and cost.high > width  # the interval is wider than the margin on both sides
    assert not comparison.practically_equal(UNSURE, FULL, [0], "cost")
    auc = comparison.difference(UNSURE, FULL, [0], "rocAuc")
    assert auc.high - auc.low > 2 * MARGINS["rocAuc"].absolute
    assert not comparison.practically_equal(UNSURE, FULL, [0], "rocAuc")


def test_differences_are_paired_by_record_and_by_replicate(comparison):
    # SHIFTED costs exactly 0.02 more than FULL in every record and replicate: a paired interval has no width,
    # although the cost varies between records and between the replicates of scenario 1.
    for scenarios in ([0], [1], [0, 1]):
        d = comparison.difference(SHIFTED, FULL, scenarios, "cost")
        assert d.difference == pytest.approx(0.02) and d.low == pytest.approx(0.02) and d.high == pytest.approx(0.02)
    assert comparison.practically_equal(SHIFTED, FULL, [1], "cost")


def test_averages_over_scenarios_use_the_same_record_weights(comparison):
    both = comparison.difference(UNSURE, FULL, [0, 1], "cost")
    per = [comparison.difference(UNSURE, FULL, [s], "cost").difference for s in (0, 1)]
    assert both.difference == pytest.approx(np.mean(per))
    assert comparison.metric(FULL, [0, 1], "cost") == pytest.approx(np.mean([4, 4.5]))


def test_relative_margins_use_the_reference_value():
    cost = Margin(0.05, 0.05)
    assert cost.width(10.0) == pytest.approx(0.5)  # 5% of the reference is larger than 0.05
    assert cost.width(0.5) == pytest.approx(0.05)  # the absolute margin is larger
    assert cost.width(0.0) == pytest.approx(0.05)  # no relative margin for a reference value of 0
    assert MARGINS["rocAuc"].width(0.8) == pytest.approx(0.005)
    assert Difference(0.0, -0.05, 0.05).within(0.05) and not Difference(0.0, -0.051, 0.0).within(0.05)


def test_decision_agreement_compares_whole_paths(comparison):
    assert comparison.decision_agreement(SAME, FULL, 0) == 1.0
    assert comparison.decision_agreement(SHIFTED, FULL, 1) == 1.0
    assert comparison.decision_agreement(UNSURE, FULL, 1) == pytest.approx(1 - np.mean(list(COIN.values())))
    assert comparison.decision_agreement(WORSE, FULL, 0) == 0.0


def test_only_complete_validation_runs_are_compared():
    run, results = synthetic_run(split="test")
    with pytest.raises(EvaluationError, match="validation"):
        RunComparison(run, results, LABELS, samples=10)
    run, results = synthetic_run(status="CANCELLED")
    with pytest.raises(EvaluationError, match="CANCELLED"):
        RunComparison(run, results, LABELS, samples=10)
    run, results = synthetic_run()
    with pytest.raises(EvaluationError, match="incomplete"):
        RunComparison(run, results[:-1], LABELS, samples=10)
    results[0] = {**results[0], "status": "FAILED"}
    with pytest.raises(EvaluationError, match="failed units"):
        RunComparison(run, results, LABELS, samples=10)
