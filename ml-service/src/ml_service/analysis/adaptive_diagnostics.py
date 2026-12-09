"""Diagnostics of the adaptive policy's value estimate on the validation split (WP-F).

For every validation record and every observation state that still has candidates, the script
samples hypothetical group values exactly as the deployed estimator ``knn-eig-v1`` does (the K
training records nearest to the observed values; neighbors are sorted by distance, so the K
nearest are the first K of the 200 nearest) and reports:

1. **Calibration of EIG** (K = 100): by decile of EIG, the mean EIG, the realized absolute change
   of the prediction and the realized reduction of log loss (bits) when the group is acquired, and
   rank correlations. Under a calibrated model the mean realized log-loss reduction equals the mean
   EIG; EIG predicts how much a prediction may move, not how much a particular error falls.
2. **Sensitivity to K** in {25, 50, 100, 200}: per record, the difference of EIG to K = 200 and the
   agreement of the adaptive decision (neutral price 0.011 bits: the provider with the highest
   positive EIG minus price, or stop) with K = 200.
3. **One-step lookahead**: for each pair of candidates, the EIG of acquiring both (both groups
   sampled from the same neighbor, so their dependence is kept) against the best single provider
   and the sum of the two single EIGs; how often the one-step rule stops although the pair's EIG
   exceeds its price, and what the pair realized in those cases.

4. **Estimator runtime per K**: the time of one call of the deployed estimator (all candidates of a
   state) for each K, measured on the same records in the initial and the one-provider states. Run it
   with ``--timing-only`` on an otherwise idle machine; parallel experiment runs distort it.

Labels and true group values are used only afterwards, to measure what acquisition actually
changed. The test split is never read. Diagnostic only: nothing here changes the policy.

Usage:  python -m ml_service.analysis.adaptive_diagnostics [--records N] [--skip-timing | --timing-only]
"""

from __future__ import annotations

import argparse
import itertools
import json
import sys
import time
from pathlib import Path

import numpy as np
import pandas as pd

from ml_service.analysis.value_estimator import NEUTRAL_PRICE_BITS, log_loss_bits, sample_records, spearman
from ml_service.artifacts import load_deployed_model
from ml_service.config import FeatureConfig, load_feature_config
from ml_service.encoding import encode_state, state_name
from ml_service.inference.predictor import Predictor
from ml_service.inference.value import ValueEstimator, binary_entropy_bits
from ml_service.paths import artifacts_dir as default_artifacts_dir
from ml_service.paths import data_dir as default_data_dir
from ml_service.training.train import load_split
from ml_service.value_reference import load_value_reference

SPLIT = "validation"
K_VALUES = (25, 50, 100, 200)
K_MAIN = 100
STOP = "STOP"


def eig(samples: np.ndarray) -> float:
    """Expected information gain (bits) of sampled predictions, as in knn-eig-v1."""
    return max(float(binary_entropy_bits(samples.mean()) - binary_entropy_bits(samples).mean()), 0.0)


def decide(gains: dict[str, float], order: list[str], price: float) -> str:
    best = max(order, key=lambda c: (gains[c] - price, -order.index(c)))
    return best if gains[best] - price > 0 else STOP


def sampled(estimator: ValueEstimator, config: FeatureConfig, observed: dict, acquired: frozenset, groups: list[tuple],
            k_max: int) -> dict[tuple, np.ndarray]:
    """Sampled predictions for each candidate group set (a provider or a pair), K_max neighbors each."""
    neighbors = estimator.neighbors(observed, k_max)
    reference = estimator.reference
    base = np.array([observed.get(f, np.nan) for f in config.model_features], dtype="float64")
    frames = []
    for providers in groups:
        rows = np.tile(base, (len(neighbors), 1))
        for provider in providers:
            cols = [reference.features.index(f) for f in config.provider(provider).features]
            rows[:, cols] = reference.values[np.ix_(neighbors, cols)]
        frames.append(encode_state(pd.DataFrame(rows, columns=list(config.model_features)), config,
                                   acquired | set(providers)))
    predictions = estimator.predictor.deployed.model.predict_proba(pd.concat(frames, ignore_index=True))[:, 1]
    return {g: p for g, p in zip(groups, predictions.reshape(len(groups), len(neighbors)), strict=True)}


def estimator_runtime(estimator: ValueEstimator, config: FeatureConfig, records: pd.DataFrame, repeats: int = 3) -> dict:
    """Milliseconds per estimator call (all candidates of a state) for each K: median and 95th percentile."""
    states = [s for s in config.observation_states() if len(s) <= 1]
    timings = {k: [] for k in K_VALUES}
    for _, record in records.iterrows():
        for state in states:
            features = list(config.observed_features(state))
            observed = {f: float(record[f]) for f in features}
            candidates = [p for p in config.provider_ids if p not in state]
            for k in K_VALUES:
                timings[k].append(min(_timed(lambda: estimator.estimate(observed, features, candidates, k))
                                      for _ in range(repeats)))
    return {f"K{k}": {"calls": len(t), "medianMs": float(np.median(t)), "p95Ms": float(np.quantile(t, 0.95))}
            for k, t in timings.items()}


def _timed(fn) -> float:
    start = time.perf_counter()
    fn()
    return (time.perf_counter() - start) * 1000


def load(data_dir: Path, artifacts: Path, config: FeatureConfig, n_records: int):
    deployed = load_deployed_model(artifacts, config)
    reference = load_value_reference(artifacts, config, deployed.metadata)
    if reference is None:
        raise SystemExit("No value reference; run python -m ml_service.training.reference first")
    estimator = ValueEstimator(Predictor(deployed, config), reference)
    records = sample_records(load_split(data_dir, SPLIT).reset_index(drop=True), n_records)
    return deployed, reference, estimator, records


def analyse(data_dir: Path, artifacts: Path, config: FeatureConfig, n_records: int) -> dict:
    deployed, reference, estimator, records = load(data_dir, artifacts, config, n_records)
    model = deployed.model
    labels = records[config.target_column].to_numpy()
    order = list(config.provider_ids)

    singles, pairs, decisions = [], [], []
    start = time.perf_counter()
    for state in config.observation_states():
        candidates = [p for p in order if p not in state]
        if not candidates:
            continue
        name = state_name(config, state)
        observed_features = list(config.observed_features(state))
        now = model.predict_proba(encode_state(records, config, state))[:, 1]
        after = {(g,): model.predict_proba(encode_state(records, config, set(state) | {g}))[:, 1] for g in candidates}
        combos = list(itertools.combinations(candidates, 2))
        for combo in combos:
            after[combo] = model.predict_proba(encode_state(records, config, set(state) | set(combo)))[:, 1]
        groups = [(g,) for g in candidates] + combos
        for i, (_, record) in enumerate(records.iterrows()):
            observed = {f: float(record[f]) for f in observed_features}
            samples = sampled(estimator, config, observed, frozenset(state), groups, max(K_VALUES))
            y = labels[i:i + 1]
            gains_by_k = {k: {g[0]: eig(samples[g][:k]) for g in groups if len(g) == 1} for k in K_VALUES}
            for g in groups:
                p_after = float(after[g][i])
                realized = float(log_loss_bits(np.array([now[i]]), y)[0] - log_loss_bits(np.array([p_after]), y)[0])
                row = {"state": name, "record": i, "providers": "+".join(g), "realizedAbsChange": abs(p_after - now[i]),
                       "realizedLogLossReduction": realized}
                if len(g) == 1:
                    row.update({f"eig{k}": gains_by_k[k][g[0]] for k in K_VALUES})
                    singles.append(row)
                else:
                    row.update({"eig": eig(samples[g][:K_MAIN]), "eigA": gains_by_k[K_MAIN][g[0]],
                                "eigB": gains_by_k[K_MAIN][g[1]],
                                "realizedBest": max(
                                    float(log_loss_bits(np.array([now[i]]), y)[0]
                                          - log_loss_bits(np.array([after[(p,)][i]]), y)[0]) for p in g)})
                    pairs.append(row)
            decisions.append({"state": name, "record": i,
                              **{f"k{k}": decide(gains_by_k[k], candidates, NEUTRAL_PRICE_BITS) for k in K_VALUES},
                              "bestPairNet": max((eig(samples[c][:K_MAIN]) - 2 * NEUTRAL_PRICE_BITS for c in combos),
                                                 default=None)})
    elapsed = time.perf_counter() - start
    single = pd.DataFrame(singles)
    pair = pd.DataFrame(pairs)
    decision = pd.DataFrame(decisions)

    calibration = {}
    for (state, provider), d in single.groupby(["state", "providers"], sort=False):
        deciles = pd.qcut(d[f"eig{K_MAIN}"].rank(method="first"), 10, labels=False)
        calibration.setdefault(state, {})[provider] = {
            "records": len(d),
            "eigMeanBits": float(d[f"eig{K_MAIN}"].mean()),
            "realizedLogLossReductionMeanBits": float(d["realizedLogLossReduction"].mean()),
            "realizedAbsChangeMean": float(d["realizedAbsChange"].mean()),
            "spearmanEigVsAbsChange": spearman(d[f"eig{K_MAIN}"], d["realizedAbsChange"]),
            "spearmanEigVsLogLossReduction": spearman(d[f"eig{K_MAIN}"], d["realizedLogLossReduction"]),
            "byDecile": [{"decile": int(q) + 1, "eigMeanBits": float(x[f"eig{K_MAIN}"].mean()),
                          "realizedLogLossReductionMeanBits": float(x["realizedLogLossReduction"].mean()),
                          "realizedAbsChangeMean": float(x["realizedAbsChange"].mean()),
                          "shareLossReduced": float((x["realizedLogLossReduction"] > 0).mean())}
                         for q, x in d.groupby(deciles)],
        }

    k_sensitivity = {}
    for state, d in single.groupby("state", sort=False):
        k_sensitivity[state] = {
            f"K{k}": {"meanAbsEigDifferenceToK200": float((d[f"eig{k}"] - d["eig200"]).abs().mean()),
                      "p95AbsEigDifferenceToK200": float((d[f"eig{k}"] - d["eig200"]).abs().quantile(0.95))}
            for k in K_VALUES if k != 200}
        dd = decision[decision["state"] == state]
        for k in K_VALUES:
            if k != 200:
                k_sensitivity[state][f"K{k}"]["decisionAgreementWithK200"] = float((dd[f"k{k}"] == dd["k200"]).mean())

    lookahead = {}
    for state, d in pair.groupby("state", sort=False):
        lookahead[state] = {
            pair_name: {
                "records": len(x),
                "pairEigMeanBits": float(x["eig"].mean()),
                "bestSingleEigMeanBits": float(x[["eigA", "eigB"]].max(axis=1).mean()),
                "sumOfSinglesMeanBits": float((x["eigA"] + x["eigB"]).mean()),
                "shareSynergy": float((x["eig"] > x["eigA"] + x["eigB"]).mean()),
                "realizedPairLogLossReductionMeanBits": float(x["realizedLogLossReduction"].mean()),
                "realizedBestSingleLogLossReductionMeanBits": float(x["realizedBest"].mean()),
            } for pair_name, x in d.groupby("providers", sort=False)}
        stops = decision[(decision["state"] == state) & (decision[f"k{K_MAIN}"] == STOP)]
        lookahead[state]["oneStepStops"] = int(len(stops))
        lookahead[state]["oneStepStopsWithPositivePairValue"] = int((stops["bestPairNet"] > 0).sum())

    return {
        "diagnosticOnly": True,
        "split": SPLIT,
        "records": len(records),
        "kValues": list(K_VALUES),
        "kMain": K_MAIN,
        "neutralPriceBits": NEUTRAL_PRICE_BITS,
        "modelVersion": deployed.version,
        "referenceVersion": reference.version,
        "units": "bits (base-2 logarithms) for EIG and log-loss reduction",
        "seconds": elapsed,
        "calibration": calibration,
        "kSensitivity": k_sensitivity,
        "lookahead": lookahead,
    }


def format_report(r: dict) -> str:
    lines = [f"Adaptive diagnostics ({r['split']}, {r['records']} records; diagnostic only)", "",
             "Calibration (K = 100): mean EIG vs realized log-loss reduction (bits), rank correlations"]
    for state, providers in r["calibration"].items():
        for p, c in providers.items():
            lines.append(f"  {state:<42}{p:<20} EIG {c['eigMeanBits']:.4f}  realized {c['realizedLogLossReductionMeanBits']:+.4f}"
                         f"  rho(|dp|) {c['spearmanEigVsAbsChange'] or 0:.2f}  rho(loss) {c['spearmanEigVsLogLossReduction'] or 0:.2f}")
    lines += ["", "Sensitivity to K: decision agreement with K = 200 (neutral price)"]
    for state, ks in r["kSensitivity"].items():
        lines.append(f"  {state:<42}" + "  ".join(f"{k} {v['decisionAgreementWithK200']:.3f}" for k, v in ks.items()))
    lines += ["", "One-step lookahead: one-step stops, and stops where a pair's EIG exceeds its price"]
    for state, d in r["lookahead"].items():
        lines.append(f"  {state:<42} stops {d['oneStepStops']}, with positive pair value {d['oneStepStopsWithPositivePairValue']}")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--data-dir", type=Path, default=default_data_dir())
    parser.add_argument("--artifacts-dir", type=Path, default=default_artifacts_dir())
    parser.add_argument("--records", type=int, default=0, help="Validation records to use (0 = all)")
    parser.add_argument("--timing-records", type=int, default=300, help="Records for the runtime measurement")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--skip-timing", action="store_true", help="Do not measure the estimator runtime")
    mode.add_argument("--timing-only", action="store_true", help="Measure only the estimator runtime")
    args = parser.parse_args(argv)
    config = load_feature_config()
    out_dir = args.artifacts_dir / "analysis"
    out_dir.mkdir(parents=True, exist_ok=True)
    if not args.timing_only:
        report = analyse(args.data_dir, args.artifacts_dir, config, args.records)
        out = out_dir / f"adaptive-diagnostics-{report['modelVersion']}-{report['referenceVersion']}.json"
        out.write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(format_report(report))
        print(f"Written to {out}")
    if not args.skip_timing:
        deployed, reference, estimator, records = load(args.data_dir, args.artifacts_dir, config, args.timing_records)
        timing = {"records": len(records), "kValues": list(K_VALUES), "modelVersion": deployed.version,
                  "referenceVersion": reference.version, "runtime": estimator_runtime(estimator, config, records)}
        out = out_dir / f"estimator-runtime-{deployed.version}-{reference.version}.json"
        out.write_text(json.dumps(timing, indent=2), encoding="utf-8")
        print("Estimator runtime per call (all candidates of a state):")
        for k, t in timing["runtime"].items():
            print(f"  {k:<5} median {t['medianMs']:.1f} ms, 95th percentile {t['p95Ms']:.1f} ms ({t['calls']} calls)")
        print(f"Written to {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
