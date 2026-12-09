"""Adaptive diagnostics: the sampling equals the deployed estimator, data access and report structure."""

import shutil

import numpy as np
import pytest

from ml_service.analysis import adaptive_diagnostics as diag
from ml_service.artifacts import load_deployed_model
from ml_service.inference.predictor import Predictor
from ml_service.inference.value import ValueEstimator
from ml_service.training.reference import build_reference
from ml_service.training.train import load_split
from ml_service.value_reference import load_value_reference


@pytest.fixture(scope="module")
def artifacts(trained, data_dir, config, tmp_path_factory):
    out = tmp_path_factory.mktemp("diagnostics-artifacts")
    shutil.copytree(trained[0], out, dirs_exist_ok=True)
    build_reference(data_dir, out, config)
    return out


@pytest.fixture(scope="module")
def estimator(artifacts, config):
    deployed = load_deployed_model(artifacts, config)
    return ValueEstimator(Predictor(deployed, config), load_value_reference(artifacts, config, deployed.metadata))


def test_prefix_sampling_equals_the_deployed_estimator_for_every_k(estimator, data_dir, config):
    record = load_split(data_dir, "validation").iloc[3]
    for state in (frozenset(), frozenset({"REPAYMENT_HISTORY"})):
        features = list(config.observed_features(state))
        observed = {f: float(record[f]) for f in features}
        candidates = [p for p in config.provider_ids if p not in state]
        samples = diag.sampled(estimator, config, observed, state, [(c,) for c in candidates], 200)
        for k in diag.K_VALUES:
            expected = estimator.estimate(observed, features, candidates, k)
            for v in expected.values:
                assert diag.eig(samples[(v.provider_id,)][:k]) == pytest.approx(v.expected_information_gain_bits, abs=1e-12)


def test_decision_and_eig_rules():
    assert diag.decide({"A": 0.05, "B": 0.02}, ["A", "B"], 0.011) == "A"
    assert diag.decide({"A": 0.01, "B": 0.0}, ["A", "B"], 0.011) == diag.STOP
    assert diag.eig(np.full(10, 0.3)) == 0.0
    assert diag.eig(np.array([0.1, 0.9])) > 0


def test_report_reads_only_training_and_validation(data_dir, artifacts, config, monkeypatch):
    read = []
    monkeypatch.setattr(diag, "load_split", lambda d, split: read.append(split) or load_split(d, split))
    report = diag.analyse(data_dir, artifacts, config, n_records=8)
    assert set(read) == {"validation"}
    assert report["diagnosticOnly"] is True and report["records"] == 8
    assert set(report["calibration"]) == set(report["kSensitivity"])
    initial = report["lookahead"]["initial"]
    assert {"REPAYMENT_HISTORY+BILLING_HISTORY", "REPAYMENT_HISTORY+PAYMENT_HISTORY",
            "BILLING_HISTORY+PAYMENT_HISTORY"} <= set(initial)
    for state in report["kSensitivity"].values():
        assert all(0 <= v["decisionAgreementWithK200"] <= 1 for v in state.values())


def test_runtime_is_measured_for_every_k(estimator, data_dir, config):
    records = load_split(data_dir, "validation").head(3)
    runtime = diag.estimator_runtime(estimator, config, records, repeats=1)
    assert set(runtime) == {f"K{k}" for k in diag.K_VALUES}
    assert all(r["calls"] == 3 * 4 and r["medianMs"] > 0 for r in runtime.values())
