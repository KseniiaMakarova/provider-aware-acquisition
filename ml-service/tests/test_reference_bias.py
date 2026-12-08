"""Reference bias diagnostic: separation of the two effects, data access and no side effects."""

import hashlib
import shutil

import numpy as np
import pytest

from ml_service.analysis import reference_bias
from ml_service.analysis.reference_bias import (
    STOP,
    VALIDATION_REFERENCE,
    LeaveOneOutEstimator,
    analyse,
    decide,
    in_memory_reference,
)
from ml_service.artifacts import load_deployed_model
from ml_service.inference.predictor import Predictor
from ml_service.inference.value import ValueEstimator
from ml_service.training.reference import build_reference
from ml_service.training.train import load_split
from ml_service.value_reference import load_value_reference, reference_dir, standardize_matrix


@pytest.fixture(scope="module")
def artifacts(trained, data_dir, config, tmp_path_factory):
    out = tmp_path_factory.mktemp("bias-artifacts")
    shutil.copytree(trained[0], out, dirs_exist_ok=True)
    build_reference(data_dir, out, config)
    return out


@pytest.fixture(scope="module")
def deployed_reference(artifacts, config):
    return load_value_reference(artifacts, config, load_deployed_model(artifacts, config).metadata)


@pytest.fixture(scope="module")
def predictor(artifacts, config):
    return Predictor(load_deployed_model(artifacts, config), config)


@pytest.fixture(scope="module")
def report(data_dir, artifacts, config):
    return analyse(data_dir, artifacts, config, n_records=12, n_subsets=4, sample_size=10)


def tree_digest(directory):
    digest = hashlib.sha256()
    for path in sorted(p for p in directory.rglob("*") if p.is_file()):
        digest.update(str(path.relative_to(directory)).encode())
        digest.update(path.read_bytes())
    return digest.hexdigest()


def test_in_memory_reference_keeps_the_deployed_scaling(deployed_reference, data_dir):
    rows = load_split(data_dir, "validation")[list(deployed_reference.features)].to_numpy(dtype="float64")
    ref = in_memory_reference(rows, deployed_reference, "x")
    assert ref.features == deployed_reference.features
    assert ref.transforms == deployed_reference.transforms
    np.testing.assert_array_equal(ref.mean, deployed_reference.mean)
    np.testing.assert_array_equal(ref.std, deployed_reference.std)
    np.testing.assert_allclose(
        ref.standardized,
        standardize_matrix(rows, deployed_reference.transforms, deployed_reference.mean, deployed_reference.std),
    )
    assert ref.metadata == {"diagnosticOnly": True}


def test_leave_one_out_never_uses_the_record_itself(predictor, deployed_reference, data_dir, config):
    validation = load_split(data_dir, "validation").reset_index(drop=True)
    rows = validation[list(deployed_reference.features)].to_numpy(dtype="float64")
    estimator = LeaveOneOutEstimator(predictor, in_memory_reference(rows, deployed_reference, "loo"))
    plain = ValueEstimator(predictor, in_memory_reference(rows, deployed_reference, "plain"))
    features = list(config.initial_features)
    for position in range(10):
        observed = {f: float(validation.loc[position, f]) for f in features}
        estimator.excluded = position
        nearest = estimator.neighbors(observed, 15)
        assert position not in nearest
        assert len(nearest) == 15
        # Apart from the excluded row, the order is the ordinary nearest-neighbor order.
        expected = [i for i in plain.neighbors(observed, 16) if i != position][:15]
        assert list(nearest) == expected
    estimator.excluded = None
    assert list(estimator.neighbors(observed, 15)) == list(plain.neighbors(observed, 15))


def test_decision_is_the_highest_positive_score_with_ties_by_order():
    order = ["A", "B", "C"]
    assert decide({"A": 0.05, "B": 0.09, "C": 0.02}, order, 0.011) == "B"
    assert decide({"A": 0.05, "B": 0.05, "C": 0.05}, order, 0.011) == "A"
    assert decide({"A": 0.011, "B": 0.0, "C": 0.005}, order, 0.011) == STOP


def test_reads_only_the_training_and_validation_splits(data_dir, artifacts, config, monkeypatch):
    read = []
    monkeypatch.setattr(reference_bias, "load_split", lambda d, split: read.append(split) or load_split(d, split))
    analyse(data_dir, artifacts, config, n_records=3, n_subsets=2, sample_size=5)
    assert sorted(set(read)) == ["train", "validation"]


def test_the_test_split_cannot_be_loaded(data_dir):
    with pytest.raises(ValueError, match="reserved"):
        load_split(data_dir, "test")


def test_report_separates_sample_variability_from_the_in_sample_effect(report, config):
    assert report["diagnosticOnly"] is True
    assert report["split"] == "validation" and report["referenceSplit"] == "train"
    assert report["trainingSubsets"] == 4
    states = report["states"]
    assert len(states) == len(config.observation_states()) - 1  # the full state has no candidates
    for state in states.values():
        for provider in state["providers"].values():
            for metric in ("eig", "meanEntropy", "meanProbability"):
                m = provider[metric]
                spread = m["sampleVariability"]["meanOverRecordsAcrossTrainingReferences"]
                effect = m["inSampleEffect"]
                assert spread["p2_5"] <= spread["mean"] <= spread["p97_5"]
                inside = spread["p2_5"] <= effect["validationReference"] <= spread["p97_5"]
                assert effect["insideSamplingSpread"] == inside
                assert (effect["beyondSamplingSpread"] == 0) == inside
        decisions = state["decisions"]
        assert 0 <= decisions["agreementBetweenTrainingReferences"]["mean"] <= 1
        assert 0 <= decisions["agreementTrainingVsValidationReference"]["mean"] <= 1


def test_report_is_reproducible(report, data_dir, artifacts, config):
    again = analyse(data_dir, artifacts, config, n_records=12, n_subsets=4, sample_size=10)
    assert {k: v for k, v in again.items() if k != "seconds"} == {k: v for k, v in report.items() if k != "seconds"}


def test_the_validation_reference_is_never_written(data_dir, artifacts, config, tmp_path):
    copy = tmp_path / "artifacts"
    shutil.copytree(artifacts, copy)
    before = tree_digest(reference_dir(copy))
    reference_bias.main(["--data-dir", str(data_dir), "--artifacts-dir", str(copy), "--records", "3",
                         "--subsets", "2", "--sample-size", "5"])
    assert tree_digest(reference_dir(copy)) == before
    written = sorted(p.name for p in (copy / "analysis").iterdir() if p.name.startswith("reference-bias"))
    assert len(written) == 1 and written[0].endswith(".json")
    assert VALIDATION_REFERENCE not in written[0]


def test_needs_at_least_two_subsets(data_dir, artifacts, config):
    with pytest.raises(ValueError, match="two training subsets"):
        analyse(data_dir, artifacts, config, n_records=3, n_subsets=1, sample_size=5)
