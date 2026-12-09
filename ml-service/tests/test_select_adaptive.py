"""The WP-F selection procedure on synthetic runs whose correct answer is known."""

import random

import numpy as np
import pytest

from ml_service.analysis import select_adaptive as sel
from ml_service.evaluation.compare import RunComparison
from ml_service.evaluation.evaluate import EvaluationError

N = 300
RECORDS = [str(i) for i in range(1, N + 1)]
LABELS = {r: int(i % 3 == 0) for i, r in enumerate(RECORDS)}
RNG = np.random.default_rng(11)
GOOD = {r: float(np.clip((0.7 if LABELS[r] else 0.25) + RNG.normal(0, 0.15), 0.02, 0.98)) for r in RECORDS}
JUNK = {r: float(RNG.uniform(0.05, 0.95)) for r in RECORDS}
HALF = {r: i % 2 for i, r in enumerate(RECORDS)}


def unit(policy, scenario, record, probability, cost, ms, path):
    return {"policyIndex": policy, "scenarioIndex": scenario, "recordId": record, "replicate": 1, "status": "OK",
            "finalProbability": probability, "totalCost": cost, "simulatedMs": ms, "attempts": len(path),
            "acquisitions": len(path), "failures": 0, "timeouts": 0, "stopReason": "S",
            "steps": [{"providerId": p, "outcome": "SUCCESS"} for p in path]}


def adaptive(index, k, cost_weight, time_weight):
    params = {"costWeightBitsPerUnit": cost_weight, "latencyWeightBitsPerSecond": time_weight, "sampleSize": k}
    key = f"ADAPTIVE@adaptive-v1[costWeightBitsPerUnit={cost_weight},latencyWeightBitsPerSecond={time_weight}," \
          f"sampleSize={k}]"
    return {"index": index, "family": "ADAPTIVE", "parameters": params, "budget": None, "key": key}


def run_of(policies, scenarios, results):
    return {"id": "run-s", "name": "synthetic", "status": "COMPLETED", "datasetSplit": "validation",
            "recordCount": N, "featureConfigVersion": "fg", "modelVersion": "m", "referenceVersion": "r",
            "codeVersion": "c", "configHash": "h" * 64, "startedAt": None, "finishedAt": None,
            "totalUnits": len(results), "policies": policies,
            "scenarios": [{"index": i, "scenario": {"version": v}} for i, v in enumerate(scenarios)]}


FULL_POLICY = {"family": "FULL_ACQUISITION", "parameters": {}, "budget": None, "key": "FULL_ACQUISITION@v1"}


def synthetic_f1(unstable_ks):
    """K values in ``unstable_ks`` behave differently on half of the records; all others behave the same."""
    configs = [(k, w) for k in sel.K_VALUES for w in sel.F1_COST]
    policies = [adaptive(i, k, w, sel.F1_TIME) for i, (k, w) in enumerate(configs)]
    policies.append({"index": len(configs), **FULL_POLICY})
    results = []
    for s in range(len(sel.F1_SCENARIOS)):
        for r in RECORDS:
            for i, (k, w) in enumerate(configs):
                if k in unstable_ks and HALF[r]:
                    results.append(unit(i, s, r, JUNK[r], 2, 400, ["A", "B"]))
                else:
                    results.append(unit(i, s, r, GOOD[r], 1, 200, ["A"]))
            results.append(unit(len(configs), s, r, GOOD[r], 3, 600, ["A", "B", "C"]))
    return run_of(policies, sel.F1_SCENARIOS, results), results


@pytest.mark.parametrize(("unstable", "expected", "fallback"),
                         [((25,), 50, False), ((), 25, False), ((25, 50, 100), 200, True), ((100,), 200, True)])
def test_k_is_the_smallest_value_of_the_plateau(unstable, expected, fallback):
    run, results = synthetic_f1(unstable)
    report = sel.select_k(RunComparison(run, results, LABELS, samples=60, seed=1))
    assert report["selectedK"] == expected and report["fallback"] is fallback
    assert len(report["checks"]) == 6 * len(sel.F1_COST) * len(sel.F1_SCENARIOS)
    if unstable == (25,):
        bad = next(c for c in report["checks"] if c["k"] == 25)
        assert bad["decisionAgreement"] == pytest.approx(0.5) and not bad["ok"]


# --- F3 ------------------------------------------------------------------------------------

PAIRS = sel.candidate_pairs()
CHEAP_FAST, CHEAP_SLOW, JUNK_CHEAPEST, FRAGILE = PAIRS[3], PAIRS[0], PAIRS[1], PAIRS[2]


def behavior(pair, scenario, record, all_junk=False):
    """(probability, cost, simulated ms) of a candidate; see the test expectations below."""
    latency = scenario in sel.LATENCY
    if all_junk:
        mix = 0.5 + 0.03 * PAIRS.index(pair)  # every candidate is clearly worse than full acquisition
        return (1 - mix) * GOOD[record] + mix * JUNK[record], 1.0, 200
    if pair == JUNK_CHEAPEST:
        return JUNK[record], 0.5, 100
    if pair == FRAGILE and scenario == "repayment-latency-10s-v1":
        return JUNK[record], 0.8, 200
    if pair == FRAGILE:
        return GOOD[record], 0.8, 200
    if pair == CHEAP_SLOW:
        return GOOD[record], 1.0, 3000 if latency else 200
    if pair == CHEAP_FAST:
        return GOOD[record], 1.01, 1000 if latency else 200
    return GOOD[record], 2.0 + 0.5 * PAIRS.index(pair), 200


def synthetic_f3(k=50, all_junk=False, seed=None):
    order = list(range(len(PAIRS) + 1))
    if seed is not None:
        random.Random(seed).shuffle(order)  # different indices and listing order of the same configurations
    policies = [adaptive(order[i], k, c, t) for i, (c, t) in enumerate(PAIRS)]
    policies.append({"index": order[-1], **FULL_POLICY})
    results = []
    for s, name in enumerate(sel.COMMON):
        for r in RECORDS:
            for i, pair in enumerate(PAIRS):
                p, cost, ms = behavior(pair, name, r, all_junk)
                results.append(unit(order[i], s, r, p, cost, ms, ["A"]))
            results.append(unit(order[-1], s, r, GOOD[r], 3.0, 600, ["A", "B", "C"]))
    if seed is not None:
        random.Random(seed).shuffle(policies)
        random.Random(seed + 1).shuffle(results)
    return run_of(policies, sel.COMMON, results), results


def key(pair, k=50):
    return adaptive(0, k, *pair)["key"]


@pytest.fixture(scope="module")
def selection():
    run, results = synthetic_f3()
    return sel.select(RunComparison(run, results, LABELS, samples=80, seed=2), 50)


def test_the_cheapest_eligible_candidate_wins_and_time_breaks_practically_equal_costs(selection):
    # CHEAP_SLOW (cost 1.0) and CHEAP_FAST (cost 1.01) are practically equal in cost; CHEAP_FAST is faster.
    assert selection["qualityCriterionMet"]
    assert selection["selected"] == key(CHEAP_FAST)
    assert selection["runnersUp"][0] == key(CHEAP_SLOW)
    trace = selection["ranking"][0]["trace"]
    assert trace["costReference"] == key(CHEAP_SLOW)
    assert sorted(trace["costEquivalent"]) == sorted([key(CHEAP_SLOW), key(CHEAP_FAST)])
    assert trace["timeReference"] == key(CHEAP_FAST)


def test_ineligible_candidates_are_excluded_and_non_robust_ones_ranked_last(selection):
    ranked = [r["policyKey"] for r in selection["ranking"]]
    assert key(JUNK_CHEAPEST) not in ranked  # cheapest, but fails the quality criterion in default-v1
    assert ranked[-1] == key(FRAGILE)  # cheaper than most, but fails in one common scenario
    assert selection["ranking"][-1]["failingScenarios"] == 1
    fragile = next(c for c in selection["candidates"] if c["policyKey"] == key(FRAGILE))
    assert fragile["eligible"] and fragile["failingScenarios"] == ["repayment-latency-10s-v1"]
    assert key(FRAGILE) not in selection["robust"] and len(selection["robust"]) == 14
    # the remaining robust candidates follow in order of cost
    rest = [p for p in PAIRS if p not in (CHEAP_FAST, CHEAP_SLOW, JUNK_CHEAPEST, FRAGILE)]
    assert ranked[2:-1] == [key(p) for p in sorted(rest, key=PAIRS.index)]


def test_the_result_does_not_depend_on_the_order_of_candidates(selection):
    for seed in (1, 2, 3):
        run, results = synthetic_f3(seed=seed)
        again = sel.select(RunComparison(run, results, LABELS, samples=80, seed=2), 50)
        assert [r["policyKey"] for r in again["ranking"]] == [r["policyKey"] for r in selection["ranking"]]
        assert again["selected"] == selection["selected"]


def test_without_an_eligible_candidate_the_fallback_is_reported():
    run, results = synthetic_f3(all_junk=True)
    report = sel.select(RunComparison(run, results, LABELS, samples=80, seed=2), 50)
    assert not report["qualityCriterionMet"] and "not demonstrated" in report["note"]
    assert report["selected"] == key(PAIRS[0])  # the smallest share of useless predictions
    assert all(r.get("fallback") for r in report["ranking"])
    # equal costs: the cheapest within a loss level is the first by key among those within it
    assert report["cheapestWithinAucLoss"]["0.01"] is None
    best = report["cheapestWithinAucLoss"]["0.05"]
    assert best is None or best["cost"] == pytest.approx(1.0)


def test_selection_refuses_a_run_with_other_configurations():
    run, results = synthetic_f3(k=100)
    with pytest.raises(EvaluationError, match="16 weight pairs at K = 50"):
        sel.select(RunComparison(run, results, LABELS, samples=10, seed=2), 50)


def test_pareto_front_and_f3_request():
    assert sel.pareto({"a": (1, 0.7), "b": (2, 0.8), "c": (2, 0.7), "d": (3, 0.8)}) == ["a", "b"]
    assert len(PAIRS) == 16 and len(set(PAIRS)) == 16
    body = sel.f3_request(50)
    assert len(body["policies"]) == 17 and body["scenarioIds"] == list(sel.COMMON) and body["replicates"] == 5
    assert all(p["policyParameters"]["sampleSize"] == 50 for p in body["policies"][:-1])
