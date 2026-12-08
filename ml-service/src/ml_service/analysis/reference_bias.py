"""Diagnostic: is the expected information gain biased because the value reference holds the
model's own training rows?

The deployed estimator (``knn-eig-v1``) samples hypothetical group values from training rows,
and the deployed model was trained on those rows, so its predictions for them may be more
confident than for new rows. That would lower ``mean H(p_k)`` and raise EIG. This is a possible
estimator bias, not a leak of validation or test values or labels.

The diagnostic compares, on validation records, EIG computed with references of the same size:

* S references of randomly drawn **training** rows (in-sample for the model);
* one reference of the **other validation** rows (the record itself is left out), which the
  model has never seen.

All references use the deployed reference's features, transforms and scaling, so only the rows
differ. Two effects are reported separately:

* **sample variability**: how much EIG, ``mean H(p_k)``, ``p̄`` and the decision move between
  the S training references only because their rows differ;
* **in-sample effect**: the difference between the validation reference and the training
  references, described as possible in-sample bias only where it lies outside the sampling spread.

Decisions are those of the adaptive policy in the neutral scenario (every provider costs 1, takes
200 ms and never fails, price 0.011 bits): acquire the provider with the highest positive
``EIG − price``, otherwise stop.

The validation-based reference exists only in memory inside this script. It is never written to
the artifacts directory, never loaded by the ML service, and never used to tune or select K, the
price coefficients or a strategy, or to produce primary results. The test split is never read.

Usage:  python -m ml_service.analysis.reference_bias [--records N] [--subsets S] [--sample-size K]
"""

from __future__ import annotations

import argparse
import itertools
import json
import sys
import time
from collections.abc import Mapping
from pathlib import Path

import numpy as np
import pandas as pd

from ml_service.analysis.value_estimator import NEUTRAL_PRICE_BITS, sample_records
from ml_service.artifacts import load_deployed_model
from ml_service.config import FeatureConfig, load_feature_config
from ml_service.encoding import state_name
from ml_service.inference.predictor import Predictor
from ml_service.inference.value import METHOD, ValueEstimator, binary_entropy_bits
from ml_service.paths import artifacts_dir as default_artifacts_dir
from ml_service.paths import data_dir as default_data_dir
from ml_service.training.train import load_split
from ml_service.value_reference import ValueReference, load_value_reference, standardize_matrix

SPLIT = "validation"
REFERENCE_SPLIT = "train"
VALIDATION_REFERENCE = "validation"
STOP = "STOP"
DEFAULT_SUBSETS = 20
# Fixed seed for drawing the training subsets, so the diagnostic is reproducible.
SUBSET_SEED = 20261208
METRICS = ("eig", "meanEntropy", "meanProbability")


def in_memory_reference(values: np.ndarray, base: ValueReference, version: str) -> ValueReference:
    """A reference with other rows but the deployed reference's features, transforms and scaling."""
    values = np.ascontiguousarray(values, dtype="float64")
    return ValueReference(
        version=version,
        features=base.features,
        values=values,
        standardized=standardize_matrix(values, base.transforms, base.mean, base.std),
        transforms=base.transforms,
        mean=base.mean,
        std=base.std,
        metadata={"diagnosticOnly": True},
    )


class LeaveOneOutEstimator(ValueEstimator):
    """Estimator whose neighbor search skips one reference row: the record being estimated."""

    excluded: int | None = None

    def neighbors(self, observed: Mapping[str, float], sample_size: int) -> np.ndarray:
        nearest = super().neighbors(observed, sample_size + 1)
        if self.excluded is not None:
            nearest = nearest[nearest != self.excluded]
        return nearest[:sample_size]


def decide(eig: Mapping[str, float], candidates: list[str], price: float) -> str:
    """The adaptive decision in the neutral scenario: highest positive EIG − price, ties by order."""
    best = max(candidates, key=lambda c: (eig[c] - price, -candidates.index(c)))
    return best if eig[best] - price > 0 else STOP


def spread(values: np.ndarray) -> dict:
    return {
        "mean": float(values.mean()),
        "sd": float(values.std(ddof=1)) if len(values) > 1 else 0.0,
        "p2_5": float(np.quantile(values, 0.025)),
        "p97_5": float(np.quantile(values, 0.975)),
        "min": float(values.min()),
        "max": float(values.max()),
    }


def compare(validation_value: float, train_values: np.ndarray) -> dict:
    """Place the validation-reference value relative to the spread of the training references."""
    s = spread(train_values)
    outside = 0.0
    if validation_value > s["p97_5"]:
        outside = validation_value - s["p97_5"]
    elif validation_value < s["p2_5"]:
        outside = validation_value - s["p2_5"]
    return {
        "validationReference": float(validation_value),
        "differenceFromTrainingMean": float(validation_value - s["mean"]),
        "beyondSamplingSpread": float(outside),
        "insideSamplingSpread": outside == 0.0,
        "zScore": float((validation_value - s["mean"]) / s["sd"]) if s["sd"] > 0 else None,
    }


def summarise(frame: pd.DataFrame, decisions: pd.DataFrame, train_names: list[str]) -> dict:
    states = {}
    for state, s in frame.groupby("state", sort=False):
        providers = {}
        for provider, d in s.groupby("provider", sort=False):
            entry = {}
            for metric in METRICS:
                wide = d.pivot(index="record", columns="reference", values=metric)
                train_means = wide[train_names].mean(axis=0).to_numpy()
                entry[metric] = {
                    # Sample variability: training references differ only in their rows.
                    "sampleVariability": {
                        "meanOverRecordsAcrossTrainingReferences": spread(train_means),
                        "meanPerRecordSdAcrossTrainingReferences": float(wide[train_names].std(axis=1, ddof=1).mean()),
                    },
                    # In-sample effect: validation rows (unseen by the model) vs training rows.
                    "inSampleEffect": compare(float(wide[VALIDATION_REFERENCE].mean()), train_means),
                    "meanPerRecordDifferenceValidationMinusTraining": float(
                        (wide[VALIDATION_REFERENCE] - wide[train_names].mean(axis=1)).mean()
                    ),
                }
            providers[provider] = entry

        wide = decisions[decisions["state"] == state].pivot(index="record", columns="reference", values="decision")
        train_pairs = [float((wide[a] == wide[b]).mean()) for a, b in itertools.combinations(train_names, 2)]
        train_validation = [float((wide[a] == wide[VALIDATION_REFERENCE]).mean()) for a in train_names]
        states[state] = {
            "providers": providers,
            "decisions": {
                "agreementBetweenTrainingReferences": spread(np.array(train_pairs)) if train_pairs else None,
                "agreementTrainingVsValidationReference": spread(np.array(train_validation)),
                "decisionSharesTraining": {
                    k: float(v) for k, v in wide[train_names].stack().value_counts(normalize=True).items()
                },
                "decisionSharesValidation": {
                    k: float(v) for k, v in wide[VALIDATION_REFERENCE].value_counts(normalize=True).items()
                },
            },
        }
    return states


def analyse(
    data_dir: Path, artifacts: Path, config: FeatureConfig, n_records: int, n_subsets: int, sample_size: int
) -> dict:
    if n_subsets < 2:
        raise ValueError("At least two training subsets are needed to measure sample variability")
    deployed = load_deployed_model(artifacts, config)
    reference = load_value_reference(artifacts, config, deployed.metadata)
    if reference is None:
        raise SystemExit("No value reference; run python -m ml_service.training.reference first")
    predictor = Predictor(deployed, config)

    features = list(reference.features)
    train_values = load_split(data_dir, REFERENCE_SPLIT)[features].to_numpy(dtype="float64")
    validation = load_split(data_dir, SPLIT).reset_index(drop=True)
    validation_values = validation[features].to_numpy(dtype="float64")
    size = len(validation_values) - 1  # the validation reference leaves the record itself out
    if size > len(train_values):
        raise ValueError("The training split is smaller than the size-matched reference")

    rng = np.random.default_rng(SUBSET_SEED)
    estimators: dict[str, ValueEstimator] = {}
    for j in range(n_subsets):
        rows = np.sort(rng.choice(len(train_values), size=size, replace=False))
        name = f"train-{j:02d}"
        estimators[name] = ValueEstimator(predictor, in_memory_reference(train_values[rows], reference, name))
    train_names = list(estimators)
    loo = LeaveOneOutEstimator(predictor, in_memory_reference(validation_values, reference, VALIDATION_REFERENCE))

    records = sample_records(validation, n_records)
    rows, decision_rows = [], []
    start = time.perf_counter()
    for state in config.observation_states():
        candidates = [p for p in config.provider_ids if p not in state]
        if not candidates:
            continue
        name_of_state = state_name(config, state)
        observed_features = list(config.observed_features(state))
        for position, record in records.iterrows():
            observed = {f: float(record[f]) for f in observed_features}
            loo.excluded = int(position)
            results = {n: e.estimate(observed, observed_features, candidates, sample_size) for n, e in estimators.items()}
            results[VALIDATION_REFERENCE] = loo.estimate(observed, observed_features, candidates, sample_size)
            for ref_name, result in results.items():
                eig = {}
                for v in result.values:
                    eig[v.provider_id] = v.expected_information_gain_bits
                    rows.append({
                        "state": name_of_state,
                        "record": int(position),
                        "reference": ref_name,
                        "provider": v.provider_id,
                        "eig": v.expected_information_gain_bits,
                        "meanEntropy": float(binary_entropy_bits(v.expected_probability)) - v.expected_information_gain_bits,
                        "meanProbability": v.expected_probability,
                    })
                decision_rows.append({
                    "state": name_of_state,
                    "record": int(position),
                    "reference": ref_name,
                    "decision": decide(eig, candidates, NEUTRAL_PRICE_BITS),
                })
    elapsed = time.perf_counter() - start

    return {
        "diagnosticOnly": True,
        "purpose": "Separate sample variability of EIG from a possible in-sample effect of training-row references",
        "method": METHOD,
        "split": SPLIT,
        "referenceSplit": REFERENCE_SPLIT,
        "records": len(records),
        "trainingSubsets": n_subsets,
        "subsetSeed": SUBSET_SEED,
        "referenceSize": size,
        "sampleSize": sample_size,
        "modelVersion": deployed.version,
        "deployedReferenceVersion": reference.version,
        "neutralPriceBits": NEUTRAL_PRICE_BITS,
        "units": "bits (base-2 logarithms); meanEntropy is mean H(p_k), meanProbability is p̄",
        "seconds": elapsed,
        "states": summarise(pd.DataFrame(rows), pd.DataFrame(decision_rows), train_names),
    }


def format_report(report: dict) -> str:
    lines = [
        f"Reference bias diagnostic (validation, {report['records']} records, {report['trainingSubsets']} training"
        f" subsets of {report['referenceSize']} rows, K = {report['sampleSize']}; diagnostic only)",
        "",
        f"{'State':<44}{'Provider':<20}{'EIG train mean':>15}{'train 95% range':>22}{'EIG valid.':>12}"
        f"{'beyond range':>14}",
    ]
    for state, s in report["states"].items():
        for provider, p in s["providers"].items():
            e = p["eig"]
            r = e["sampleVariability"]["meanOverRecordsAcrossTrainingReferences"]
            lines.append(
                f"{state:<44}{provider:<20}{r['mean']:>15.4f}{f'{r['p2_5']:.4f} to {r['p97_5']:.4f}':>22}"
                f"{e['inSampleEffect']['validationReference']:>12.4f}{e['inSampleEffect']['beyondSamplingSpread']:>14.4f}"
            )
    lines += ["", f"{'State':<44}{'decision agreement train vs train':>36}{'train vs validation':>22}"]
    for state, s in report["states"].items():
        d = s["decisions"]
        tt = d["agreementBetweenTrainingReferences"]
        tv = d["agreementTrainingVsValidationReference"]
        lines.append(f"{state:<44}{tt['mean']:>36.3f}{tv['mean']:>22.3f}")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--data-dir", type=Path, default=default_data_dir())
    parser.add_argument("--artifacts-dir", type=Path, default=default_artifacts_dir())
    parser.add_argument("--records", type=int, default=500, help="Validation records to use (0 = all)")
    parser.add_argument("--subsets", type=int, default=DEFAULT_SUBSETS, help="Size-matched training subsets (S)")
    parser.add_argument("--sample-size", type=int, default=100, help="Nearest reference records (K)")
    args = parser.parse_args(argv)

    config = load_feature_config()
    report = analyse(args.data_dir, args.artifacts_dir, config, args.records, args.subsets, args.sample_size)
    out_dir = args.artifacts_dir / "analysis"
    out_dir.mkdir(parents=True, exist_ok=True)
    out = out_dir / f"reference-bias-{report['modelVersion']}-{report['deployedReferenceVersion']}.json"
    out.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(format_report(report))
    print(f"\nWritten to {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
