"""Offline evaluator: weighted metrics, replicates, pairing, refusals and the round trip with the backend API."""

import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import numpy as np
import pytest
from sklearn.metrics import average_precision_score, brier_score_loss, log_loss, roc_auc_score

from ml_service.evaluation import metrics
from ml_service.evaluation.__main__ import main
from ml_service.evaluation.labels import load_labels
from ml_service.evaluation.evaluate import EvaluationError, evaluate

RNG = np.random.default_rng(5)


def test_weighted_metrics_equal_scikit_learn_with_sample_weights():
    n = 300
    y = RNG.integers(0, 2, n).astype(float)
    p = np.round(RNG.random(n), 2)  # rounding creates ties
    w = np.vstack([np.ones(n), RNG.integers(0, 4, n), RNG.integers(0, 3, n)]).astype(float)
    for row in range(len(w)):
        sw = w[row]
        assert metrics.roc_auc(y, p, w)[row] == pytest.approx(roc_auc_score(y, p, sample_weight=sw), abs=1e-12)
        assert metrics.average_precision(y, p, w)[row] == pytest.approx(
            average_precision_score(y, p, sample_weight=sw), abs=1e-12)
        assert metrics.log_loss(y, p, w)[row] == pytest.approx(log_loss(y, np.clip(p, 1e-15, 1 - 1e-15),
                                                                          sample_weight=sw), abs=1e-12)
        assert metrics.brier(y, p, w)[row] == pytest.approx(brier_score_loss(y, p, sample_weight=sw), abs=1e-12)


def test_bootstrap_weights_are_reproducible_resamples():
    w = metrics.bootstrap_weights(50, 20, seed=1)
    assert w.shape == (20, 50)
    assert (w.sum(axis=1) == 50).all()
    assert (w == metrics.bootstrap_weights(50, 20, seed=1)).all()
    assert not (w == metrics.bootstrap_weights(50, 20, seed=2)).all()


# --- A small synthetic run ---------------------------------------------------------------

RECORDS = [str(i) for i in range(1, 201)]
LABELS = {r: int(i % 4 == 0) for i, r in enumerate(RECORDS)}


def unit(policy, scenario, record, replicate, probability, cost, path):
    return {"policyIndex": policy, "scenarioIndex": scenario, "recordId": record, "replicate": replicate,
            "status": "OK", "initialProbability": 0.3, "finalProbability": probability, "totalCost": cost,
            "simulatedMs": 200 * len(path), "attempts": len(path), "acquisitions": len(path), "failures": 0,
            "timeouts": 0, "stopReason": "X", "steps": [{"providerId": p, "outcome": "SUCCESS"} for p in path]}


def probability(record, shift):
    """A useful but imperfect prediction for the record."""
    base = 0.7 if LABELS[record] else 0.3
    return float(np.clip(base + 0.25 * np.sin(int(record) * 1.7 + shift), 0.01, 0.99))


def synthetic_run():
    run = {"id": "run-1", "status": "COMPLETED", "datasetSplit": "validation", "recordCount": len(RECORDS),
           "totalUnits": len(RECORDS) * (3 + 3 * 2),
           "configHash": "h" * 64,
           "policies": [{"index": 0, "family": "FULL_ACQUISITION", "budget": None, "key": "FULL"},
                        {"index": 1, "family": "STATIC_IMPORTANCE", "budget": {"maxAttempts": 1}, "key": "REP1"},
                        {"index": 2, "family": "FIXED_ORDER", "budget": None, "key": "FIXED"}],
           "scenarios": [{"index": 0, "scenario": {"version": "neutral"}},
                         {"index": 1, "scenario": {"version": "noisy"}}]}
    results = []
    for r in RECORDS:
        # Scenario 0 is deterministic (one replicate); scenario 1 has two replicates for every policy.
        results.append(unit(0, 0, r, 1, probability(r, 0), 3, ["A", "B", "C"]))
        results.append(unit(1, 0, r, 1, probability(r, 1), 1, ["A"]))
        results.append(unit(2, 0, r, 1, probability(r, 0), 3, ["A", "B", "C"]))  # same behavior as policy 0
        for k in (1, 2):
            results.append(unit(0, 1, r, k, probability(r, 0.1 * k), 3, ["A", "B", "C"]))
            results.append(unit(1, 1, r, k, probability(r, 1 + 0.1 * k), 1, ["A"]))
            results.append(unit(2, 1, r, k, probability(r, 2 + 0.1 * k), 2, ["A", "C"]))
    return run, results


def group(payload, policy, scenario):
    return next(g for g in payload["groups"] if g["policyIndex"] == policy and g["scenarioIndex"] == scenario)


def comparison(payload, policy, scenario):
    return next(c for c in payload["comparisons"] if c["policyIndex"] == policy and c["scenarioIndex"] == scenario)


@pytest.fixture(scope="module")
def payload():
    run, results = synthetic_run()
    return evaluate(run, results, LABELS, "sha", samples=300, seed=1)


def test_metrics_are_computed_per_replicate_and_averaged(payload):
    y = np.array([LABELS[r] for r in RECORDS], dtype=float)
    per_replicate = [roc_auc_score(y, [probability(r, 1 + 0.1 * k) for r in RECORDS]) for k in (1, 2)]
    m = group(payload, 1, 1)["metrics"]["rocAuc"]
    assert m["value"] == pytest.approx(np.mean(per_replicate), abs=1e-12)
    assert m["replicateSd"] == pytest.approx(np.std(per_replicate, ddof=1), abs=1e-12)
    assert m["low"] <= m["value"] <= m["high"]
    assert group(payload, 1, 0)["replicates"] == 1
    assert group(payload, 1, 0)["metrics"]["cost"] == {"value": 1.0, "low": 1.0, "high": 1.0, "replicateSd": 0.0}
    loss = log_loss(y, [probability(r, 1) for r in RECORDS])
    assert group(payload, 1, 0)["metrics"]["logLoss"]["value"] == pytest.approx(loss, abs=1e-12)


def test_differences_are_paired_by_record_and_replicate(payload):
    # Identical predictions give a difference of exactly zero with a zero-width interval.
    same = comparison(payload, 2, 0)["differences"]["rocAuc"]
    assert same == {"difference": 0.0, "low": 0.0, "high": 0.0}
    d = comparison(payload, 1, 1)["differences"]["rocAuc"]
    expected = group(payload, 1, 1)["metrics"]["rocAuc"]["value"] - group(payload, 0, 1)["metrics"]["rocAuc"]["value"]
    assert d["difference"] == pytest.approx(expected, abs=1e-12)
    assert d["low"] <= d["difference"] <= d["high"]
    assert comparison(payload, 1, 0)["differences"]["cost"]["difference"] == pytest.approx(-2.0)
    assert all(c["referencePolicyIndex"] == 0 for c in payload["comparisons"])


def test_identical_behavior_is_reported_as_one_group(payload):
    assert payload["equivalentBehavior"] == [
        {"scenarioIndex": 0, "scenarioId": "neutral", "policyIndices": [0, 2], "policyKeys": ["FULL", "FIXED"]}]


def test_the_payload_holds_aggregates_only(payload):
    text = json.dumps(payload)
    for key in ("recordId", "finalProbability", '"label"', "recordIds"):
        assert key not in text
    assert payload["records"] == 200 and payload["positives"] == 50
    assert payload["conventions"]["logLoss"] == "natural logarithm (nats)"


def test_groups_with_failed_units_are_reported_and_not_evaluated():
    run, results = synthetic_run()
    failed = next(r for r in results if r["policyIndex"] == 1 and r["scenarioIndex"] == 1 and r["recordId"] == "7")
    failed.update(status="ERROR", finalProbability=None)
    payload = evaluate(run, results, LABELS, "sha", samples=50, seed=1)
    assert payload["complete"] is False
    assert payload["incompleteGroups"] == [{"policyIndex": 1, "scenarioIndex": 1, "units": 400, "ok": 399,
                                            "expected": 400}]
    assert all(not (g["policyIndex"] == 1 and g["scenarioIndex"] == 1) for g in payload["groups"])
    assert all(not (c["policyIndex"] == 1 and c["scenarioIndex"] == 1) for c in payload["comparisons"])


@pytest.mark.parametrize("drop", [
    lambda r: r["recordId"] == "7" and r["policyIndex"] == 1 and r["scenarioIndex"] == 1,  # one unit
    lambda r: r["replicate"] == 2 and r["policyIndex"] == 1 and r["scenarioIndex"] == 1,  # a whole replicate
    lambda r: r["policyIndex"] == 2 and r["scenarioIndex"] == 0,  # a whole group
])
def test_missing_units_are_refused_not_skipped(drop):
    run, results = synthetic_run()
    with pytest.raises(EvaluationError, match="incomplete"):
        evaluate(run, [r for r in results if not drop(r)], LABELS, "sha", samples=20, seed=1)


def test_a_complete_run_says_so(payload):
    assert payload["complete"] is True and payload["incompleteGroups"] == []
    assert payload["units"] == 200 * 9


def test_unfinished_runs_and_missing_labels_are_refused():
    run, results = synthetic_run()
    with pytest.raises(EvaluationError, match="RUNNING"):
        evaluate({**run, "status": "RUNNING"}, results, LABELS, "sha")
    with pytest.raises(EvaluationError, match="no label"):
        evaluate(run, results, {r: v for r, v in LABELS.items() if r != "5"}, "sha")


def test_only_validation_labels_with_id_and_label_are_read(tmp_path):
    (tmp_path / "validation.csv").write_text("ID,label\n1,0\n2,1\n", encoding="utf-8")
    labels, digest = load_labels(tmp_path, "validation")
    assert labels == {"1": 0, "2": 1} and len(digest) == 64
    (tmp_path / "test.csv").write_text("ID,label\n1,0\n", encoding="utf-8")
    with pytest.raises(EvaluationError, match="freeze manifest"):
        load_labels(tmp_path, "test")
    (tmp_path / "validation.csv").write_text("ID,label,LIMIT_BAL\n1,0,5\n", encoding="utf-8")
    with pytest.raises(EvaluationError, match="exactly the columns"):
        load_labels(tmp_path, "validation")


def test_command_line_evaluates_a_run_through_the_backend_api(tmp_path):
    run, results = synthetic_run()
    run["id"] = "run-1"
    stored = {}

    class FakeBackend(BaseHTTPRequestHandler):
        def _send(self, body):
            data = json.dumps(body).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):  # noqa: N802
            self._send({"results": results} if self.path.endswith("export?format=json") else run)

        def do_PUT(self):  # noqa: N802
            stored["path"] = self.path
            stored["body"] = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            self.send_response(204)
            self.end_headers()

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), FakeBackend)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        labels = tmp_path / "labels"
        labels.mkdir()
        (labels / "validation.csv").write_text("ID,label\n" + "".join(f"{r},{v}\n" for r, v in LABELS.items()),
                                               encoding="utf-8")
        code = main(["evaluate", "--run", "run-1", "--backend", f"http://127.0.0.1:{server.server_port}",
                     "--labels-dir", str(labels), "--out", str(tmp_path / "out"), "--samples", "50"])
    finally:
        server.shutdown()
    assert code == 0
    assert stored["path"] == "/api/v1/experiments/run-1/evaluation"
    written = json.loads((tmp_path / "out" / "evaluation.json").read_text(encoding="utf-8"))
    assert stored["body"]["groups"] == written["groups"]
    assert written["bootstrap"] == {"samples": 50, "seed": 20261209}
