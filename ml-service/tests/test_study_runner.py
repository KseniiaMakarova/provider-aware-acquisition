"""Execution of the study: checks before and after every run, the R = 10 rerun, and stopping at problems."""

import urllib.error

import pytest

from ml_service.analysis import study_matrix as sm
from ml_service.analysis import study_runner as runner

COMMIT = "abc1234"


def run_policy(index, planned):
    request = planned.request
    family = "STATIC_IMPORTANCE" if request["policyId"] == "REPAYMENT_FIRST" else planned.family
    budget = request.get("budget") or ({"maxAttempts": 1} if request["policyId"] == "REPAYMENT_FIRST" else None)
    full = None if budget is None else {"maxAttempts": None, "maxCost": None, "maxSimulatedMs": None, **budget}
    return {"index": index, "family": family, "parameters": dict(request.get("policyParameters") or {}),
            "budget": full, "key": f"key-{planned.label}"}


class FakeBackend:
    """Plays the backend: every created run completes after two polls and is evaluated after one more."""

    def __init__(self, sd=0.0, code=COMMIT, failed=0, complete=True, wrong_policy=False, preview_units=None):
        self.sd, self.code, self.failed, self.complete = sd, code, failed, complete
        self.wrong_policy, self.preview_units = wrong_policy, preview_units
        self.runs, self.polls, self.created = {}, {}, []

    def _policies(self, body):
        planned = sm.configurations(tuple(sorted({p["policyParameters"]["entropyThresholdBits"]
                                                   for p in body["policies"] if p["policyId"] == "SIMPLE_THRESHOLD"})))
        policies = [run_policy(i, p) for i, p in enumerate(planned)]
        if self.wrong_policy:
            policies[0], policies[1] = policies[1], policies[0]
        return policies

    def _units(self, body):
        planned = sm.configurations(tuple(sorted({p["policyParameters"]["entropyThresholdBits"]
                                                   for p in body["policies"] if p["policyId"] == "SIMPLE_THRESHOLD"})))
        return sum(sm.scenario_units(planned, s, body["replicates"]) for s in body["scenarioIds"])

    def preview(self, body):
        return {"totalUnits": self.preview_units or self._units(body), "configHash": "hash-" + body["name"],
                "codeVersion": self.code, "policies": [{"key": p["key"]} for p in self._policies(body)]}

    def create_run(self, body):
        run_id = f"run-{len(self.created) + 1}"
        self.created.append(body)
        units = self._units(body)
        self.runs[run_id] = {
            "id": run_id, "name": body["name"], "status": "QUEUED", "datasetSplit": "validation", "recordCount": 4500,
            "totalUnits": units, "doneUnits": units, "failedUnits": self.failed, "codeVersion": self.code,
            "configHash": "hash-" + body["name"], "modelVersion": runner.MODEL_VERSION,
            "referenceVersion": runner.REFERENCE_VERSION, "featureConfigVersion": runner.FEATURE_CONFIG_VERSION,
            "startedAt": "2026-12-10T10:00:00Z", "finishedAt": "2026-12-10T10:10:00Z",
            "policies": self._policies(body), "replicates": body["replicates"],
            "scenarios": [{"index": i, "scenario": {"version": s}} for i, s in enumerate(body["scenarioIds"])]}
        self.polls[run_id] = 0
        return dict(self.runs[run_id])

    def run(self, run_id):
        self.polls[run_id] += 1
        if self.polls[run_id] >= 2:
            self.runs[run_id]["status"] = "COMPLETED"
        return dict(self.runs[run_id])

    def evaluation(self, run_id):
        if self.polls[run_id] < 3:
            self.polls[run_id] += 1
            raise urllib.error.HTTPError("u", 404, "not found", None, None)
        run = self.runs[run_id]
        groups = []
        for s in run["scenarios"]:
            for p in run["policies"]:
                r = run["replicates"] if s["scenario"]["version"] in sm.STOCHASTIC else 1
                metric = {"value": 0.77, "low": 0.76, "high": 0.78, "replicateSd": self.sd}
                groups.append({"policyIndex": p["index"], "scenarioId": s["scenario"]["version"], "replicates": r,
                               "metrics": {"rocAuc": metric, "logLoss": metric}})
        return {"status": "OK", "evaluatedAt": "2026-12-10T10:15:00Z",
                "evaluation": {"complete": self.complete, "incompleteGroups": [] if self.complete else [{"x": 1}],
                               "groups": groups, "units": run["totalUnits"], "records": 4500, "split": "validation"}}


def settled(tmp_path):
    sm.save_study({**sm.load_study(tmp_path), "thresholds": [0.5, 0.6, 0.65, 0.7, 0.8, 0.9],
                   "matchedThreshold": 0.65, "thresholdChecks": [{"costDifference": 0.014}]}, tmp_path)


def execute(tmp_path, backend, state=(COMMIT, True), only="original"):
    log = []
    code = runner.execute(backend, tmp_path, only, sleep=lambda s: None, state=lambda: state,
                          table_bytes=lambda: 1000, log=log.append)
    return code, log


def test_a_group_runs_with_every_check_and_records_its_provenance(tmp_path):
    settled(tmp_path)
    backend = FakeBackend()
    code, log = execute(tmp_path, backend)
    assert code == 0 and len(backend.created) == 1 and "passed" in log[1]
    entry = sm.load_study(tmp_path)["runs"][0]
    assert entry["checks"] == "passed" and entry["codeVersion"] == COMMIT and entry["totalUnits"] == 1_116_000
    assert entry["durationSeconds"] == 600 and entry["unitsPerSecond"] == pytest.approx(1_116_000 / 600)
    assert entry["provenance"]["modelVersion"] == runner.MODEL_VERSION and entry["evaluatedAt"]
    assert sm.load_study(tmp_path)["replicateChecks"]["run-1"]  # unreliable-v1 is stochastic
    assert execute(tmp_path, backend)[0] == 0 and len(backend.created) == 1  # nothing left in this group


def test_a_triggered_replicate_rule_queues_and_runs_the_scenario_with_ten_replicates(tmp_path):
    settled(tmp_path)
    backend = FakeBackend(sd=0.05)  # SE 0.022 > a quarter of the half-width 0.0025
    code, log = execute(tmp_path, backend)
    assert code == 0 and len(backend.created) == 2
    rerun = backend.created[1]
    assert rerun["scenarioIds"] == ["unreliable-v1"] and rerun["replicates"] == 10 and len(rerun["policies"]) == 28
    study = sm.load_study(tmp_path)
    assert study["raisedReplicates"] == {"unreliable-v1": 10}
    assert study["runs"][0]["supersededScenarios"] == ["unreliable-v1"]
    assert sm.current_runs(study)["unreliable-v1"] == "run-2" and sm.current_runs(study)["default-v1"] == "run-1"
    assert "run-2" not in study["replicateChecks"]  # the rule raises R once, to 10


@pytest.mark.parametrize(("backend", "state", "message"), [
    (FakeBackend(), (COMMIT, False), "uncommitted"),
    (FakeBackend(code="0000000"), (COMMIT, True), "code version"),
    (FakeBackend(preview_units=5), (COMMIT, True), "preview"),
])
def test_execution_stops_before_a_run_that_could_not_be_trusted(tmp_path, backend, state, message):
    settled(tmp_path)
    code, log = execute(tmp_path, backend, state)
    assert code == 1 and message in log[-1] and not backend.created


@pytest.mark.parametrize(("backend", "message"), [
    (FakeBackend(failed=3), "failedUnits"),
    (FakeBackend(complete=False), "evaluation incomplete"),
    (FakeBackend(wrong_policy=True), "configurations"),
])
def test_execution_stops_after_a_run_with_a_problem(tmp_path, backend, message):
    settled(tmp_path)
    code, log = execute(tmp_path, backend, only=None)
    assert code == 1 and "STOPPED after WP-G original" in log[-1] and message in log[-1]
    assert len(backend.created) == 1  # the next groups are not started
    assert sm.load_study(tmp_path)["runs"][0]["checks"] != "passed"


def test_nothing_runs_without_a_settled_threshold_or_confirmation(tmp_path, capsys):
    backend = FakeBackend()
    code, log = execute(tmp_path, backend)
    assert code == 1 and "not settled" in log[-1] and not backend.created
    assert runner.main(["--study-dir", str(tmp_path), "execute"]) == 0
    assert "Not started" in capsys.readouterr().out
