"""The WP-G design: configurations, runs and unit counts, the threshold check and the replicate rule."""

import json

import pytest

from ml_service.analysis import study_matrix as sm


def as_run_policy(index: int, planned: sm.Planned) -> dict:
    """A configuration as a run stores it (what the backend makes of the request)."""
    request = planned.request
    family = "STATIC_IMPORTANCE" if request["policyId"] == "REPAYMENT_FIRST" else planned.family
    budget = request.get("budget") or ({"maxAttempts": 1} if request["policyId"] == "REPAYMENT_FIRST" else None)
    params = dict(request.get("policyParameters") or {})
    if family == "RANDOM":
        params.setdefault("seed", 1)
    full_budget = None if budget is None else {"maxAttempts": None, "maxCost": None, "maxSimulatedMs": None, **budget}
    return {"index": index, "family": family, "parameters": params, "budget": full_budget,
            "key": f"{family}{json.dumps(params, sort_keys=True)}{json.dumps(budget, sort_keys=True)}"}


def test_the_study_has_27_configurations_with_the_approved_settings():
    planned = sm.configurations()
    labels = [p.label for p in planned]
    assert len(planned) == 27 and len(set(labels)) == 27
    assert sum(p.family == "ADAPTIVE" for p in planned) == 8
    assert [p.label for p in planned if p.family == "SIMPLE_THRESHOLD"] == [
        "SIMPLE_THRESHOLD h=0.5", "SIMPLE_THRESHOLD h=0.6", "SIMPLE_THRESHOLD h=0.7", "SIMPLE_THRESHOLD h=0.8",
        "SIMPLE_THRESHOLD h=0.9"]
    by_label = {p.label: p.request for p in planned}
    assert by_label[sm.SELECTED_ADAPTIVE]["policyParameters"] == {
        "sampleSize": 200, "costWeightBitsPerUnit": 0.005, "latencyWeightBitsPerSecond": 0.005}
    assert by_label[sm.BUDGETED_ADAPTIVE] == {"policyId": "ADAPTIVE", "policyParameters": sm.SELECTED,
                                              "budget": {"maxAttempts": 1}}
    assert by_label["COST_FIRST cost<=2"]["budget"] == {"maxCost": 2}
    assert by_label["LATENCY_FIRST time<=400ms"]["budget"] == {"maxSimulatedMs": 400}
    assert by_label["RANDOM k=1"]["policyParameters"] == by_label["RANDOM k=2"]["policyParameters"] == {"seed": 1}
    adaptive = [p.request["policyParameters"] for p in planned if p.family == "ADAPTIVE" and "budget" not in p.request]
    assert sorted(a["costWeightBitsPerUnit"] for a in adaptive) == list(sm.ADAPTIVE_COST_WEIGHTS)
    assert all(a["sampleSize"] == 200 and a["latencyWeightBitsPerSecond"] == 0.005 for a in adaptive)
    # Every configuration is recognized again from what a run stores.
    assert [sm.label_of(as_run_policy(i, p)) for i, p in enumerate(planned)] == labels


def test_unknown_configurations_are_not_given_a_study_label():
    planned = {p.label: p for p in sm.configurations()}
    other_k = as_run_policy(0, planned[sm.SELECTED_ADAPTIVE])
    other_k["parameters"]["sampleSize"] = 100
    with pytest.raises(ValueError, match="not a study configuration"):
        sm.label_of(other_k)
    other_seed = as_run_policy(0, planned["RANDOM k=1"])
    other_seed["parameters"]["seed"] = 7
    with pytest.raises(ValueError):
        sm.label_of(other_seed)


def test_eight_runs_cover_every_scenario_once_with_the_runner_unit_rule():
    planned = sm.configurations()
    assert sm.scenario_units(planned, "default-v1", 5) == 157_500  # 25 x 4,500 + 2 RANDOM x 5 x 4,500
    assert sm.scenario_units(planned, "unreliable-v1", 5) == 607_500  # 27 x 5 x 4,500
    runs = sm.study_runs(planned)
    assert len(runs) == 8 and sum(r.units for r in runs) == 6_007_500
    assert {r.group: r.units for r in runs} == {
        "original": 1_080_000, "cost": 630_000, "latency": 472_500, "availability": 472_500,
        "reliability-a": 1_215_000, "reliability-b": 607_500, "timeouts": 1_215_000, "combined": 315_000}
    assert max(r.units for r in runs) <= sm.MAX_UNITS_PER_RUN
    assert sorted(s for r in runs for s in r.scenarios) == sorted(sm.SCENARIOS) and len(sm.SCENARIOS) == 21
    body = runs[0].request(planned)
    assert body["records"] == {"mode": "ALL"} and body["replicates"] == 5 and len(body["policies"]) == 27


def test_a_scenario_raised_to_ten_replicates_runs_alone_for_every_configuration():
    planned = sm.configurations()
    runs = sm.study_runs(planned, {"repayment-failure-30-v1": 10})
    by_name = {r.name: r for r in runs}
    assert by_name["WP-G reliability-a (validation)"].scenarios == ("repayment-failure-10-v1",)
    alone = by_name["WP-G repayment-failure-30-v1 R=10 (validation)"]
    assert alone.replicates == 10 and alone.units == 27 * 10 * 4500 == 1_215_000
    assert sum(r.units for r in runs) == 6_007_500 + 607_500
    with pytest.raises(ValueError, match="stochastic"):
        sm.study_runs(planned, {"default-v1": 10})

    study = {"runs": [{"name": "a", "runId": "r1", "scenarios": ["repayment-failure-10-v1", "repayment-failure-30-v1"]}]}
    raised = sm.raise_replicates(study, "repayment-failure-30-v1")
    assert raised["raisedReplicates"] == {"repayment-failure-30-v1": 10}
    assert raised["runs"][0]["supersededScenarios"] == ["repayment-failure-30-v1"]
    raised["runs"].append({"name": "b", "runId": "r2", "scenarios": ["repayment-failure-30-v1"]})
    assert sm.current_runs(raised) == {"repayment-failure-10-v1": "r1", "repayment-failure-30-v1": "r2"}
    with pytest.raises(ValueError, match="already"):
        sm.raise_replicates(raised, "repayment-failure-30-v1")


@pytest.mark.parametrize(("costs", "adaptive", "covered", "chosen", "proposal"), [
    ({0.5: 2.0, 0.6: 1.45, 0.7: 1.2, 0.8: 0.9, 0.9: 0.6}, 1.41, True, 0.6, None),
    ({0.5: 2.0, 0.6: 1.7, 0.7: 1.2, 0.8: 0.9, 0.9: 0.6}, 1.41, False, 0.7, 0.65),  # bracketed: midpoint
    ({0.6: 1.7, 0.6125: 1.2}, 1.41, False, 0.6125, None),  # neighbors too close: closest cost, exhausted
    ({0.5: 2.4, 0.6: 2.1, 0.7: 1.8, 0.8: 1.7, 0.9: 1.6}, 1.41, False, 0.9, 0.95),  # all too costly: go higher
    ({0.5: 1.0, 0.6: 0.9, 0.7: 0.8}, 1.41, False, 0.5, 0.45),  # all too cheap: go lower
    ({0.05: 1.0, 0.1: 0.9}, 1.41, False, 0.05, None),  # lower bound reached
    ({0.6: 1.5625, 0.7: 1.4375}, 1.5, True, 0.6, None),  # equal distance (exact in binary): the smaller h
])
def test_the_threshold_grid_is_checked_and_refined_from_cost_only(costs, adaptive, covered, chosen, proposal):
    result = sm.threshold_coverage(costs, adaptive)
    assert result["covered"] is covered and result["chosen"] == chosen and result["next"] == proposal
    assert result["exhausted"] is (not covered and proposal is None)
    assert result["costDifference"] == pytest.approx(costs[chosen] - adaptive)


def test_the_threshold_check_run_and_its_costs():
    body = sm.threshold_check_request((0.7, 0.5))
    assert body["scenarioIds"] == ["default-v1"] and body["replicates"] == 1
    assert body["policies"][0]["policyParameters"] == sm.SELECTED
    assert [p["policyParameters"]["entropyThresholdBits"] for p in body["policies"][1:]] == [0.5, 0.7]
    planned = sm.configurations((0.5, 0.7))
    run = {"policies": [as_run_policy(0, next(p for p in planned if p.label == sm.SELECTED_ADAPTIVE)),
                        as_run_policy(1, next(p for p in planned if p.label == "SIMPLE_THRESHOLD h=0.5"))],
           "scenarios": [{"index": 0, "scenario": {"version": "default-v1"}}]}
    summary = {"groups": [{"policyIndex": 0, "scenarioIndex": 0, "summary": {"cost": {"mean": 1.41}}},
                          {"policyIndex": 1, "scenarioIndex": 0, "summary": {"cost": {"mean": 1.9}}}]}
    assert sm.costs_from_summary(run, summary) == {sm.SELECTED_ADAPTIVE: 1.41, "SIMPLE_THRESHOLD h=0.5": 1.9}


def test_the_replicate_rule_compares_the_standard_error_with_a_quarter_of_the_half_width():
    planned = {p.label: p for p in sm.configurations()}
    run = {"policies": [as_run_policy(0, planned[sm.SELECTED_ADAPTIVE]), as_run_policy(1, planned["FULL_ACQUISITION"]),
                        as_run_policy(2, planned["REPAYMENT_FIRST"])]}

    def group(policy, sd, low, high, replicates=5):
        metric = {"value": 0.77, "low": low, "high": high, "replicateSd": sd}
        return {"policyIndex": policy, "scenarioId": "unreliable-v1", "replicates": replicates,
                "metrics": {"rocAuc": metric, "logLoss": metric}}

    # half-width 0.01 -> limit 0.0025; SE = sd / sqrt(5)
    evaluation = {"groups": [group(0, 0.006, 0.76, 0.78), group(1, 0.005, 0.76, 0.78), group(2, 0.5, 0.0, 1.0),
                             group(0, 0.5, 0.0, 1.0, replicates=1)]}
    rows = sm.replicate_checks(run, evaluation)
    assert {(r["configuration"], r["metric"]): r["triggered"] for r in rows} == {
        (sm.SELECTED_ADAPTIVE, "rocAuc"): True, (sm.SELECTED_ADAPTIVE, "logLoss"): True,
        ("FULL_ACQUISITION", "rocAuc"): False, ("FULL_ACQUISITION", "logLoss"): False}
    assert rows[0]["configuration"] == sm.SELECTED_ADAPTIVE
    assert rows[0]["standardError"] == pytest.approx(0.006 / 5 ** 0.5)
    assert rows[0]["limit"] == pytest.approx(0.0025)


class FakeClient:
    def __init__(self, *args, **kwargs):
        self.created = []

    def create_run(self, body):
        self.created.append(body)
        return {"id": "run-1", "status": "QUEUED", "totalUnits": 1, "configHash": "h"}

    def preview(self, body):
        return {"totalUnits": sm.study_runs(sm.configurations())[0].units, "configHash": "h"}


def test_nothing_is_started_without_confirmation_or_a_settled_threshold(tmp_path, monkeypatch, capsys):
    clients = []
    monkeypatch.setattr(sm, "BackendClient", lambda *a, **k: clients.append(FakeClient()) or clients[-1])
    assert sm.main(["--study-dir", str(tmp_path), "submit", "--group", "original", "--confirm"]) == 1
    assert "not settled" in capsys.readouterr().err

    sm.save_study({**sm.load_study(tmp_path), "matchedThreshold": 0.7}, tmp_path)
    assert sm.main(["--study-dir", str(tmp_path), "submit", "--group", "original"]) == 0
    assert "Not started" in capsys.readouterr().out
    assert sm.main(["--study-dir", str(tmp_path), "threshold-check", "--submit"]) == 0
    assert all(not c.created for c in clients)

    assert sm.main(["--study-dir", str(tmp_path), "submit", "--group", "original", "--confirm"]) == 0
    assert len(clients[-1].created) == 1
    study = sm.load_study(tmp_path)
    assert study["runs"][0]["runId"] == "run-1" and study["runs"][0]["scenarios"][0] == "default-v1"
    assert sm.main(["--study-dir", str(tmp_path), "submit", "--group", "original", "--confirm"]) == 1
    assert "already been started" in capsys.readouterr().err


class CheckClient:
    """Two completed check runs: the initial grid, then one added threshold."""

    def __init__(self, costs_by_run):
        self.costs_by_run = costs_by_run

    def run(self, run_id):
        thresholds = sorted(self.costs_by_run[run_id])
        planned = {p.label: p for p in sm.configurations(tuple(thresholds))}
        policies = [as_run_policy(0, planned[sm.SELECTED_ADAPTIVE])] + [
            as_run_policy(i + 1, planned[sm.threshold_label(h)]) for i, h in enumerate(thresholds)]
        return {"id": run_id, "name": "check", "status": "COMPLETED", "datasetSplit": "validation",
                "recordCount": 4500, "codeVersion": "abc", "configHash": "h", "modelVersion": "m",
                "referenceVersion": "r", "featureConfigVersion": "fg-2", "startedAt": "s", "finishedAt": "f",
                "policies": policies, "scenarios": [{"index": 0, "scenario": {"version": "default-v1"}}]}

    def summary(self, run_id):
        thresholds = sorted(self.costs_by_run[run_id])
        groups = [{"policyIndex": 0, "scenarioIndex": 0, "summary": {"cost": {"mean": 1.41}}}]
        groups += [{"policyIndex": i + 1, "scenarioIndex": 0, "summary": {"cost": {"mean": self.costs_by_run[run_id][h]}}}
                   for i, h in enumerate(thresholds)]
        return {"groups": groups}


def test_the_threshold_procedure_keeps_every_step_and_its_provenance(tmp_path, monkeypatch, capsys):
    client = CheckClient({"c1": {0.5: 2.0, 0.6: 1.7, 0.7: 1.2, 0.8: 0.9, 0.9: 0.6}, "c2": {0.65: 1.45}})
    monkeypatch.setattr(sm, "BackendClient", lambda *a, **k: client)
    base = ["--study-dir", str(tmp_path)]
    assert sm.main(base + ["threshold-result", "--run", "c1"]) == 0
    study = sm.load_study(tmp_path)
    assert study["thresholds"] == [0.5, 0.6, 0.65, 0.7, 0.8, 0.9] and study["matchedThreshold"] is None
    first = study["thresholdChecks"][0]
    assert first["step"] == 1 and first["next"] == 0.65 and first["runs"][0]["id"] == "c1"
    assert first["runs"][0]["scenarios"] == ["default-v1"] and len(first["runs"][0]["configurations"]) == 6

    capsys.readouterr()
    assert sm.main(base + ["threshold-check"]) == 0  # only the new threshold is costed next
    body = json.loads(capsys.readouterr().out.split("Not started")[0])
    assert [p["policyParameters"].get("entropyThresholdBits") for p in body["policies"]] == [None, 0.65]

    assert sm.main(base + ["threshold-result", "--run", "c1", "--run", "c2"]) == 0
    study = sm.load_study(tmp_path)
    assert [c["step"] for c in study["thresholdChecks"]] == [1, 2]
    second = study["thresholdChecks"][1]
    assert second["covered"] and second["chosen"] == 0.65 and study["matchedThreshold"] == 0.65
    assert second["costs"]["0.65"] == 1.45 and [r["id"] for r in second["runs"]] == ["c1", "c2"]
    assert len(sm.configurations(tuple(study["thresholds"]))) == 28
