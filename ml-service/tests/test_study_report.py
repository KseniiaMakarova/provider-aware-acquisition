"""The WP-G report on a synthetic study whose answers are known: tables, comparisons, subgroups,
figures and provenance, and that nothing per record leaves the analysis."""

import json
import xml.etree.ElementTree as ET
from collections import defaultdict

import numpy as np
import pytest

from ml_service.analysis import study_matrix as sm
from ml_service.analysis import study_report as sr
from ml_service.evaluation.compare import RunComparison
from ml_service.evaluation.evaluate import evaluate

N = 600
RECORDS = [f"rec-{i:04d}" for i in range(N)]
# Positives every 4th record, but only every 12th among the first 120 (a group with few positives).
LABELS = {r: int(i % 12 == 0 if i < 120 else i % 4 == 0) for i, r in enumerate(RECORDS)}
RNG = np.random.default_rng(5)
GOOD = {r: float(np.clip((0.65 if LABELS[r] else 0.2) + RNG.normal(0, 0.12), 0.02, 0.98)) for r in RECORDS}
WEAK = {r: float(np.clip((0.45 if LABELS[r] else 0.3) + RNG.normal(0, 0.15), 0.02, 0.98)) for r in RECORDS}
P0 = {r: float(np.clip((0.4 if LABELS[r] else 0.25) + RNG.normal(0, 0.2), 0.02, 0.98)) for r in RECORDS}
SAMPLES, SEED = 40, 3
SCENARIOS = ("default-v1", "unreliable-v1")


def adaptive_path(i: int) -> list[str]:
    if i < 120:
        return ["PAYMENT_HISTORY"]
    if i < 170:
        return ["PAYMENT_HISTORY", "BILLING_HISTORY"]
    if i < 420 and not LABELS[RECORDS[i]]:
        return ["BILLING_HISTORY"]
    return ["REPAYMENT_HISTORY"]


ORDER = ("REPAYMENT_HISTORY", "BILLING_HISTORY", "PAYMENT_HISTORY")


def first_eig(i: int) -> dict[str, float]:
    """EIG at the first decision. Repayment ranks first for most records, also where the policy calls Payment
    first (i < 120); a tie of Billing and Payment (Billing comes first in the configuration); Payment first."""
    if 420 <= i < 430:
        return {"PAYMENT_HISTORY": 0.05, "BILLING_HISTORY": 0.05, "REPAYMENT_HISTORY": 0.01}
    if 430 <= i < 560:
        return {"REPAYMENT_HISTORY": 0.02, "BILLING_HISTORY": 0.01, "PAYMENT_HISTORY": 0.09}
    return {"REPAYMENT_HISTORY": 0.08, "BILLING_HISTORY": 0.01, "PAYMENT_HISTORY": 0.02}


def as_run_policy(index: int, planned: sm.Planned) -> dict:
    request = planned.request
    family = "STATIC_IMPORTANCE" if request["policyId"] == "REPAYMENT_FIRST" else planned.family
    budget = request.get("budget") or ({"maxAttempts": 1} if request["policyId"] == "REPAYMENT_FIRST" else None)
    params = dict(request.get("policyParameters") or {})
    full_budget = None if budget is None else {"maxAttempts": None, "maxCost": None, "maxSimulatedMs": None, **budget}
    return {"index": index, "family": family, "parameters": params, "budget": full_budget,
            "key": f"{planned.label}|{family}"}


def behavior(label: str, i: int, replicate: int, stochastic: bool) -> tuple[float, list[str], float]:
    """(probability, providers called, cost) of a configuration for record i."""
    r = RECORDS[i]
    shift = 0.01 * replicate if stochastic else 0.0
    if label == "FULL_ACQUISITION":
        return GOOD[r] + shift, ["REPAYMENT_HISTORY", "BILLING_HISTORY", "PAYMENT_HISTORY"], 3.0
    if label == "INITIAL_ONLY":
        return P0[r], [], 0.0
    if label == "REPAYMENT_FIRST":
        return 0.8 * GOOD[r] + 0.2 * WEAK[r] + shift, ["REPAYMENT_HISTORY"], 1.0
    if label == sm.SELECTED_ADAPTIVE:
        path = adaptive_path(i)
        p = GOOD[r] if path == ["REPAYMENT_HISTORY"] else WEAK[r]
        return p + shift, path, float(len(path))
    if label == sm.BUDGETED_ADAPTIVE:
        path = adaptive_path(i)[:1]
        return (GOOD[r] if path == ["REPAYMENT_HISTORY"] else WEAK[r]) + shift, path, 1.0
    if label.startswith("SIMPLE_THRESHOLD"):
        h = float(label.split("h=")[1])
        return h * WEAK[r] + (1 - h) * GOOD[r] + shift, ["REPAYMENT_HISTORY"], 2.6 - 2 * h
    calls = 2 if "k=2" in label else 1
    return WEAK[r] + shift, ["REPAYMENT_HISTORY", "PAYMENT_HISTORY"][:calls], float(calls)


def stop_reason(label: str) -> str:
    """Different strategies stop for different reasons, as in real runs."""
    if label.startswith("ADAPTIVE"):
        return "INSUFFICIENT_EXPECTED_BENEFIT"
    return "BUDGET_EXHAUSTED" if "k=" in label or label == "REPAYMENT_FIRST" else "ALL_PROVIDERS_ACQUIRED"


def synthetic_study():
    planned = sm.configurations()
    policies = [as_run_policy(i, p) for i, p in enumerate(planned)]
    results = []
    for s, scenario in enumerate(SCENARIOS):
        stochastic = scenario in sm.STOCHASTIC
        for p in planned:
            index = planned.index(p)
            replicates = 2 if stochastic or p.family == "RANDOM" else 1
            for k in range(1, replicates + 1):
                for i, r in enumerate(RECORDS):
                    prob, path, cost = behavior(p.label, i, k, stochastic)
                    outcomes = ["FAILURE" if stochastic and k == 2 and j == len(path) - 1 and i % 3 == 0 else "SUCCESS"
                                for j in range(len(path))]
                    results.append({
                        "policyIndex": index, "scenarioIndex": s, "recordId": r, "replicate": k, "status": "OK",
                        "initialProbability": P0[r], "finalProbability": float(np.clip(prob, 0.01, 0.99)),
                        "totalCost": cost, "simulatedMs": 200 * len(path), "attempts": len(path),
                        "acquisitions": outcomes.count("SUCCESS"), "failures": outcomes.count("FAILURE"),
                        "timeouts": 0, "stopReason": stop_reason(p.label),
                        "steps": [{"providerId": x, "outcome": o} for x, o in zip(path, outcomes)],
                        "firstDecisionEig": first_eig(i) if p.family == "ADAPTIVE" else None})
    run = {"id": "run-study", "name": "synthetic study", "status": "COMPLETED", "datasetSplit": "validation",
           "recordCount": N, "totalUnits": len(results), "configHash": "h" * 64, "policies": policies,
           "scenarios": [{"index": i, "scenario": {"version": v}} for i, v in enumerate(SCENARIOS)]}
    return run, results


def summary_of(results: list[dict]) -> dict:
    groups = defaultdict(list)
    for r in results:
        groups[(r["policyIndex"], r["scenarioIndex"])].append(r)
    out = []
    for (p, s), rows in sorted(groups.items()):
        out.append({"policyIndex": p, "scenarioIndex": s, "summary": {
            "cost": {"mean": float(np.mean([r["totalCost"] for r in rows]))},
            "simulatedMs": {"mean": float(np.mean([r["simulatedMs"] for r in rows]))},
            "providers": {"REPAYMENT_HISTORY": {"attempted": 1.0, "acquired": 1.0}},
            "stopReasons": {"S": 1.0}, "executionUsMean": 1500.0}})
    return {"groups": out}


@pytest.fixture(scope="module")
def study():
    run, results = synthetic_study()
    evaluation = evaluate(run, results, LABELS, "sha-test", samples=SAMPLES, seed=SEED)
    cmp = RunComparison(run, results, LABELS, SAMPLES, SEED)
    summary = summary_of(results)
    selected = next(p["index"] for p in run["policies"] if sm.label_of(p) == sm.SELECTED_ADAPTIVE)
    views = [sr.ScenarioView(s, cmp, evaluation, summary, sr.initial_probabilities(results, i),
                             sr.highest_eig_providers(results, i, selected, ORDER))
             for i, s in enumerate(SCENARIOS)]
    plan = {"matchedThreshold": 0.7, "thresholdChecks": [{"costDifference": 0.05}]}
    files = sr.build(plan, views, {"split": "validation", "labelsSha256": "sha-test"}, SAMPLES, SEED)
    return {"run": run, "results": results, "cmp": cmp, "views": views, "files": files, "plan": plan,
            "evaluation": evaluation, "summary": summary}


def table(study, name):
    return json.loads(study["files"][f"tables/{name}.json"])


def test_every_table_figure_and_the_provenance_are_written(study):
    files = study["files"]
    for name in ("configurations", "primary-comparisons", "secondary-comparison", "operations", "equivalent-behavior",
                 "replicate-variation", "subgroups"):
        assert f"tables/{name}.json" in files and f"tables/{name}.csv" in files
    assert {f for f in files if f.startswith("figures/")} == {
        f"figures/{kind}-{s}.svg" for kind in ("quality-cost", "quality-time") for s in SCENARIOS}
    provenance = json.loads(files["provenance.json"])
    assert provenance["analysisVersion"] == sr.ANALYSIS_VERSION and provenance["labelsSha256"] == "sha-test"
    assert provenance["matchedThreshold"] == "SIMPLE_THRESHOLD h=0.7" and provenance["thresholdCostMatchedInDefault"]
    assert provenance["bootstrap"] == {"samples": SAMPLES, "seed": SEED}
    assert provenance["subgroups"] == {"minimumRecords": 100, "unstableBelowPerClass": 20}


def test_configurations_table_has_every_configuration_and_the_criterion_only_for_the_selected_one(study):
    rows = table(study, "configurations")
    assert len(rows) == 27 * len(SCENARIOS)
    with_criterion = [r for r in rows if "qualityCriterion" in r]
    assert {r["configuration"] for r in with_criterion} == {sm.SELECTED_ADAPTIVE} and len(with_criterion) == 2
    full = next(r for r in rows if r["configuration"] == "FULL_ACQUISITION" and r["scenarioId"] == "default-v1")
    assert full["againstFull"] is None and full["relativeToFull"]["cost"] == 1.0
    stochastic = next(r for r in rows if r["configuration"] == "FULL_ACQUISITION" and r["scenarioId"] == "unreliable-v1")
    assert stochastic["replicates"] == 2


def test_primary_comparisons_are_the_paired_differences_of_the_run(study):
    rows = table(study, "primary-comparisons")
    assert len(rows) == 3 * len(SCENARIOS)
    cmp, view = study["cmp"], study["views"][0]
    selected, repayment = view.policy(sm.SELECTED_ADAPTIVE), view.policy("REPAYMENT_FIRST")
    row = next(r for r in rows if r["scenarioId"] == "default-v1" and r["other"] == "REPAYMENT_FIRST")
    expected = cmp.difference(selected, repayment, [0], "logLoss")
    assert row["differences"]["logLoss"] == pytest.approx(
        {"difference": expected.difference, "low": expected.low, "high": expected.high})
    # adaptive calls 650 providers for 600 records here; repayment first one each
    assert row["differences"]["cost"]["difference"] == pytest.approx(650 / 600 - 1)
    first = next(r for r in rows if r["scenarioId"] == "default-v1" and r["other"] == "FULL_ACQUISITION")
    assert "meetsCriterion" in first["qualityCriterion"] and "qualityCriterion" not in row
    threshold = next(r for r in rows if r["other"] == "SIMPLE_THRESHOLD h=0.7" and r["scenarioId"] == "default-v1")
    assert threshold["costMatchedInDefault"] is True
    assert threshold["costDifference"] == pytest.approx(650 / 600 - (2.6 - 1.4))


def test_secondary_comparison_reports_the_resources_both_used(study):
    row = next(r for r in table(study, "secondary-comparison") if r["scenarioId"] == "default-v1")
    assert row["comparison"].startswith("equal attempt budget")
    assert row["values"][sm.BUDGETED_ADAPTIVE]["attempts"] == pytest.approx(1.0)
    assert row["values"]["REPAYMENT_FIRST"]["cost"] == pytest.approx(1.0)


def test_subgroups_are_defined_per_record_and_suppressed_or_flagged_as_required(study):
    rows = table(study, "subgroups")
    default = [r for r in rows if r["scenarioId"] == "default-v1"]
    noisy = [r for r in rows if r["scenarioId"] == "unreliable-v1"]
    assert {r["definition"] for r in default} == {"initial-uncertainty quintile", "adaptive first call",
                                                  "highest EIG at the first decision", "adaptive path",
                                                  "adaptive vs repayment first"}
    assert {r["definition"] for r in noisy} == {"initial-uncertainty quintile", "adaptive first call",
                                                "highest EIG at the first decision"}
    for definition in {r["definition"] for r in rows}:
        for scenario in SCENARIOS:
            sizes = [r["records"] for r in rows if r["definition"] == definition and r["scenarioId"] == scenario]
            assert not sizes or sum(sizes) == N
    quintiles = [r for r in default if r["definition"] == "initial-uncertainty quintile"]
    assert [r["records"] for r in quintiles] == [120] * 5

    path = {r["group"]: r for r in default if r["definition"] == "adaptive path"}
    unstable = path["PAYMENT_HISTORY"]
    assert unstable["records"] == 120 and unstable["positives"] == 10 and unstable["unstable"] is True
    assert set(unstable["strategies"]) == {sm.SELECTED_ADAPTIVE, "FULL_ACQUISITION", "REPAYMENT_FIRST",
                                           "SIMPLE_THRESHOLD h=0.7"}
    assert "rocAuc" in unstable["strategies"][sm.SELECTED_ADAPTIVE]
    small = path["PAYMENT_HISTORY > BILLING_HISTORY"]
    assert small["records"] == 50 and "suppressed" in small and "positives" not in small
    assert all(set(m) == {"cost", "simulatedMs"} for m in small["strategies"].values())
    single = path["BILLING_HISTORY"]
    assert single["positives"] == 0 and "one outcome class" in single["note"]
    assert all("rocAuc" not in m and "logLoss" in m for m in single["strategies"].values())
    assert set(single["differences"][f"{sm.SELECTED_ADAPTIVE} - FULL_ACQUISITION"]) == {"logLoss"}
    first = {r["group"]: r["records"] for r in default if r["definition"] == "adaptive first call"}
    assert first == {"BILLING_HISTORY": 188, "PAYMENT_HISTORY": 170, "REPAYMENT_HISTORY": 242}
    # same providers and outcomes count as the same path, although the two stop for different reasons
    agree = {r["group"]: r["records"] for r in default if r["definition"] == "adaptive vs repayment first"}
    assert agree == {"same path": 242, "different path": 358}


def test_nothing_per_record_is_written(study):
    for name, text in study["files"].items():
        assert "rec-" not in text, name
        for field in ("recordId", "finalProbability", "initialProbability"):
            assert field not in text, (name, field)


def test_figures_are_valid_svg_with_one_point_per_configuration(study):
    svg = study["files"]["figures/quality-cost-default-v1.svg"]
    root = ET.fromstring(svg)
    points = [c for c in root.iter("{http://www.w3.org/2000/svg}circle")
              if c.find("{http://www.w3.org/2000/svg}title") is not None]
    assert len(points) == 27
    front = json.loads(study["files"]["tables/pareto.json"])["default-v1"]["cost"]
    assert "INITIAL_ONLY" in front  # the cheapest configuration
    view = study["views"][0]
    points = {label: (view.cmp.metric(i, [0], "cost"), view.cmp.metric(i, [0], "rocAuc"))
              for i, label in view.labels.items()}
    for label, (cost, auc) in points.items():
        dominated = any(c <= cost and a >= auc and (c < cost or a > auc) for other, (c, a) in points.items()
                        if other != label)
        assert dominated is (label not in front), label


def test_the_report_refuses_an_unsettled_threshold_missing_scenarios_or_inconsistent_first_calls(study):
    with pytest.raises(sr.StudyError, match="threshold"):
        sr.build({}, study["views"], {})
    with pytest.raises(sr.StudyError, match="missing"):
        sr.check_scenarios(["default-v1"], SCENARIOS)
    run, results = synthetic_study()
    selected = next(p["index"] for p in run["policies"] if sm.label_of(p) == sm.SELECTED_ADAPTIVE)
    for r in results:
        if r["policyIndex"] == selected and r["scenarioIndex"] == 1 and r["replicate"] == 2 and r["recordId"] == RECORDS[0]:
            r["steps"] = [{"providerId": "BILLING_HISTORY", "outcome": "SUCCESS"}]
    cmp = RunComparison(run, results, LABELS, SAMPLES, SEED)
    view = sr.ScenarioView("unreliable-v1", cmp, study["evaluation"], study["summary"], sr.initial_probabilities(results, 1),
                           sr.highest_eig_providers(results, 1, selected, ORDER))
    with pytest.raises(sr.StudyError, match="first call"):
        sr.memberships(view)


class FakeBackend:
    def __init__(self, run, results, evaluation, summary):
        self.data = run, results, evaluation, summary

    def run(self, run_id):
        return self.data[0]

    def results(self, run_id):
        return self.data[1]

    def evaluation(self, run_id):
        return {"status": "OK", "evaluatedAt": "2026-12-10T00:00:00Z", "evaluation": self.data[2]}

    def summary(self, run_id):
        return self.data[3]


def test_the_command_reports_every_current_run_with_its_provenance(tmp_path, monkeypatch):
    from ml_service.data.prepare import LABEL_COLUMN

    labels_dir = tmp_path / "labels"
    labels_dir.mkdir()
    (labels_dir / "validation.csv").write_text(
        f"ID,{LABEL_COLUMN}\n" + "".join(f"{r},{y}\n" for r, y in LABELS.items()), encoding="utf-8")
    _, sha = sr.load_labels(labels_dir, "validation")
    run, results = synthetic_study()
    run.update({"name": "synthetic", "codeVersion": "abc1234", "modelVersion": "m", "referenceVersion": "r",
                "featureConfigVersion": "fg-2", "startedAt": "s", "finishedAt": "f"})
    evaluation = evaluate(run, results, LABELS, sha, samples=SAMPLES, seed=SEED)
    backend = FakeBackend(run, results, evaluation, summary_of(results))
    monkeypatch.setattr(sr, "BackendClient", lambda *a, **k: backend)
    monkeypatch.setattr(sm, "SCENARIOS", SCENARIOS)
    study_dir = tmp_path / "study"
    sm.save_study({"thresholds": list(sm.THRESHOLDS), "matchedThreshold": 0.7,
                   "thresholdChecks": [{"costDifference": 0.05}], "raisedReplicates": {},
                   "runs": [{"name": "WP-G x", "runId": "run-study", "scenarios": list(SCENARIOS)}]}, study_dir)
    out = tmp_path / "out"
    args = ["--study-dir", str(study_dir), "--out", str(out), "--labels-dir", str(labels_dir),
            "--samples", str(SAMPLES), "--seed", str(SEED)]
    assert sr.main(args) == 0
    provenance = json.loads((out / "provenance.json").read_text(encoding="utf-8"))
    assert provenance["runs"][0]["id"] == "run-study" and provenance["runs"][0]["codeVersion"] == "abc1234"
    assert provenance["runs"][0]["scenarios"] == sorted(SCENARIOS) and provenance["labelsSha256"] == sha
    assert provenance["analysisCode"]["commit"]
    assert (out / "tables" / "subgroups.csv").exists() and (out / "figures" / "quality-time-unreliable-v1.svg").exists()

    # evaluated with another label file: refused
    backend.data = (run, results, {**evaluation, "labelsSha256": "other"}, summary_of(results))
    assert sr.main(args) == 1


def test_the_highest_eig_provider_is_reported_apart_from_the_first_call(study):
    rows = [r for r in table(study, "subgroups") if r["scenarioId"] == "default-v1"]
    highest = {r["group"]: r["records"] for r in rows if r["definition"] == "highest EIG at the first decision"}
    # Repayment has the highest EIG also for the 120 records whose first call is Payment; the Billing-Payment
    # tie goes to Billing (earlier in the configuration).
    assert highest == {"BILLING_HISTORY": 10, "PAYMENT_HISTORY": 130, "REPAYMENT_HISTORY": 460}
    first = {r["group"]: r["records"] for r in rows if r["definition"] == "adaptive first call"}
    assert first != highest


def test_highest_eig_needs_the_stored_estimates_and_one_first_decision_per_record():
    run, results = synthetic_study()
    selected = next(p["index"] for p in run["policies"] if sm.label_of(p) == sm.SELECTED_ADAPTIVE)
    assert sr.highest_eig_providers(results, 0, selected, ORDER)[RECORDS[0]] == "REPAYMENT_HISTORY"
    without = [{**r, "firstDecisionEig": None} for r in results]
    with pytest.raises(sr.StudyError, match="no first-decision estimates"):
        sr.highest_eig_providers(without, 0, selected, ORDER)
    changed = [dict(r) for r in results]
    unit = next(r for r in changed if r["policyIndex"] == selected and r["scenarioIndex"] == 1 and r["replicate"] == 2)
    unit["firstDecisionEig"] = {"BILLING_HISTORY": 0.5}
    with pytest.raises(sr.StudyError, match="differs between replicates"):
        sr.highest_eig_providers(changed, 1, selected, ORDER)
