"""Evaluation of one experiment run: label-based quality metrics, operational means, intervals,
paired differences and groups of configurations that behaved identically.

Definitions (docs/decisions/004-evaluation-and-adaptive-selection.md):

* Positive class: default (label 1). Probabilities are the final predictions of each unit.
* A replicate is a full pass of all records with one set of simulated outcomes. Every metric is
  computed within a replicate over all records and then averaged over replicates; records are never
  pooled across replicates. A configuration with one replicate (its outcomes cannot differ) is
  compared with every replicate of another configuration.
* Intervals: paired bootstrap over records, percentile 95%. One bootstrap sample is a set of record
  weights used for every configuration, scenario and replicate of the run, so differences are
  paired by record and by simulated outcome. Within a sample, a metric is computed per replicate and
  averaged, exactly as the point estimate.
* Log loss uses natural logarithms (nats).
* Completeness: every unit of the run must have a result. A configuration and scenario with a failed
  unit (or a record without every replicate) gets no metrics and no comparisons; it is listed under
  ``incompleteGroups`` and the payload says ``complete: false``.
"""

from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass

import numpy as np

from ml_service.evaluation.metrics import QUALITY, bootstrap_weights, mean

EVALUATOR_VERSION = "eval-v1"
DEFAULT_SAMPLES = 2000
DEFAULT_SEED = 20261209
CHUNK = 250
OPERATIONAL = {
    "cost": "totalCost",
    "simulatedMs": "simulatedMs",
    "attempts": "attempts",
    "acquisitions": "acquisitions",
    "failures": "failures",
    "timeouts": "timeouts",
}


class EvaluationError(ValueError):
    """The run cannot be evaluated (wrong split, missing labels, unfinished run)."""


@dataclass
class Group:
    policy: int
    scenario: int
    replicates: int
    probabilities: np.ndarray  # (replicates, records)
    operational: dict[str, np.ndarray]  # name -> (replicates, records)
    signature: tuple


def _chunked(fn, y: np.ndarray, p: np.ndarray, w: np.ndarray) -> np.ndarray:
    return np.concatenate([fn(y, p, w[i:i + CHUNK]) for i in range(0, len(w), CHUNK)])


def _interval(samples: np.ndarray) -> tuple[float, float]:
    low, high = np.nanpercentile(samples, [2.5, 97.5])
    return float(low), float(high)


def _groups(run: dict, results: list[dict], records: list[str]) -> tuple[dict, list[dict]]:
    index = {r: i for i, r in enumerate(records)}
    by_group: dict[tuple[int, int], list[dict]] = defaultdict(list)
    for r in results:
        by_group[(r["policyIndex"], r["scenarioIndex"])].append(r)
    groups, incomplete = {}, []
    for (p, s), rows in sorted(by_group.items()):
        replicates = max(r["replicate"] for r in rows)
        ok = [r for r in rows if r["status"] == "OK"]
        if len(ok) != len(rows) or len(rows) != replicates * len(records):
            incomplete.append({"policyIndex": p, "scenarioIndex": s, "units": len(rows), "ok": len(ok),
                               "expected": replicates * len(records)})
            continue
        probabilities = np.full((replicates, len(records)), np.nan)
        operational = {k: np.full((replicates, len(records)), np.nan) for k in OPERATIONAL}
        paths = {}
        for r in ok:
            i, k = index[r["recordId"]], r["replicate"] - 1
            probabilities[k, i] = r["finalProbability"]
            for name, field in OPERATIONAL.items():
                operational[name][k, i] = float(r[field])
            paths[(r["recordId"], r["replicate"])] = tuple((x["providerId"], x["outcome"]) for x in r["steps"])
        if np.isnan(probabilities).any():
            incomplete.append({"policyIndex": p, "scenarioIndex": s, "units": len(rows), "ok": len(ok),
                               "expected": replicates * len(records)})
            continue
        groups[(p, s)] = Group(p, s, replicates, probabilities, operational,
                               (replicates, tuple(sorted(paths.items()))))
    return groups, incomplete


def _metric_values(group: Group, y: np.ndarray, weights: np.ndarray) -> dict[str, np.ndarray]:
    """For each metric: an array (replicates, samples) of values under the given weights."""
    values = {}
    for name, fn in QUALITY.items():
        values[name] = np.stack([_chunked(fn, y, group.probabilities[k], weights) for k in range(group.replicates)])
    for name in OPERATIONAL:
        values[name] = np.stack([mean(group.operational[name][k], weights) for k in range(group.replicates)])
    return values


def _paired(a: np.ndarray, b: np.ndarray) -> np.ndarray:
    """Difference per replicate, averaged over replicates; a one-replicate side is used for every replicate."""
    replicates = max(len(a), len(b))
    pick = lambda x, k: x[0] if len(x) == 1 else x[k]  # noqa: E731
    return np.mean([pick(a, k) - pick(b, k) for k in range(replicates)], axis=0)


def _is_full_reference(policy: dict) -> bool:
    return policy["family"] == "FULL_ACQUISITION" and not policy.get("budget")


def check_complete(run: dict, results: list[dict], labels: dict[str, int]) -> list[str]:
    """The run's record IDs in a fixed order, after checking that the run is completed, every unit has a
    result and every record has a label. A missing record, replicate or group is never skipped silently."""
    if run["status"] != "COMPLETED":
        raise EvaluationError(f"Run {run['id']} is {run['status']}; only completed runs are evaluated")
    records = sorted({r["recordId"] for r in results}, key=lambda x: (len(x), x))
    missing = [r for r in records if r not in labels]
    if missing:
        raise EvaluationError(f"{len(missing)} records of the run have no label, e.g. {missing[:5]}; wrong label file?")
    if len(records) != run["recordCount"]:
        raise EvaluationError(f"The results cover {len(records)} records, the run has {run['recordCount']}")
    if len(results) != run["totalUnits"]:
        raise EvaluationError(f"The run has {run['totalUnits']} units but {len(results)} results; it is incomplete")
    expected = {(p["index"], s["index"]) for p in run["policies"] for s in run["scenarios"]}
    present = {(r["policyIndex"], r["scenarioIndex"]) for r in results}
    if present != expected:
        raise EvaluationError(f"Policy and scenario combinations without results: {sorted(expected - present)}")
    return records


def evaluate(run: dict, results: list[dict], labels: dict[str, int], labels_sha256: str,
             samples: int = DEFAULT_SAMPLES, seed: int = DEFAULT_SEED) -> dict:
    """The evaluation payload of a completed run (aggregates only; no per-record labels or losses)."""
    records = check_complete(run, results, labels)
    y = np.array([labels[r] for r in records], dtype="float64")
    groups, incomplete = _groups(run, results, records)

    ones = np.ones((1, len(records)))
    weights = bootstrap_weights(len(records), samples, seed)
    point = {key: _metric_values(g, y, ones) for key, g in groups.items()}
    boot = {key: _metric_values(g, y, weights) for key, g in groups.items()}

    policies = {p["index"]: p for p in run["policies"]}
    scenarios = {s["index"]: s["scenario"]["version"] for s in run["scenarios"]}
    group_rows = []
    for (p, s), g in groups.items():
        metrics = {}
        for name in point[(p, s)]:
            per_replicate = point[(p, s)][name][:, 0]
            low, high = _interval(boot[(p, s)][name].mean(axis=0))
            metrics[name] = {"value": float(per_replicate.mean()), "low": low, "high": high,
                             "replicateSd": float(per_replicate.std(ddof=1)) if g.replicates > 1 else 0.0}
        group_rows.append({"policyIndex": p, "policyKey": policies[p]["key"], "scenarioIndex": s,
                           "scenarioId": scenarios[s], "replicates": g.replicates, "metrics": metrics})

    comparisons = []
    for s in sorted(scenarios):
        references = [p for p in sorted(policies) if _is_full_reference(policies[p]) and (p, s) in groups]
        if not references:
            continue
        ref = references[0]
        for p in sorted(policies):
            if p == ref or (p, s) not in groups:
                continue
            diffs = {}
            for name in point[(p, s)]:
                value = float(_paired(point[(p, s)][name], point[(ref, s)][name])[0])
                low, high = _interval(_paired(boot[(p, s)][name], boot[(ref, s)][name]))
                diffs[name] = {"difference": value, "low": low, "high": high}
            comparisons.append({"scenarioIndex": s, "scenarioId": scenarios[s], "policyIndex": p,
                                "referencePolicyIndex": ref, "differences": diffs})

    equivalence = []
    for s in sorted(scenarios):
        same: dict[tuple, list[int]] = defaultdict(list)
        for (p, s2), g in groups.items():
            if s2 == s:
                same[g.signature].append(p)
        for members in same.values():
            if len(members) > 1:
                equivalence.append({"scenarioIndex": s, "scenarioId": scenarios[s], "policyIndices": sorted(members),
                                    "policyKeys": [policies[m]["key"] for m in sorted(members)]})

    positives = int(y.sum())
    return {
        "evaluatorVersion": EVALUATOR_VERSION,
        "experimentId": run["id"],
        "configHash": run["configHash"],
        "split": run["datasetSplit"],
        "labelsSha256": labels_sha256,
        "records": len(records),
        "positives": positives,
        "prevalence": positives / len(records),
        "conventions": {
            "positiveClass": "default (label 1)",
            "logLoss": "natural logarithm (nats)",
            "prAuc": "average precision",
            "replicates": "metric within each replicate over all records, then the mean over replicates",
            "interval": "paired bootstrap over records, percentile 95%",
        },
        "bootstrap": {"samples": samples, "seed": seed},
        "units": len(results),
        "complete": not incomplete,
        "groups": group_rows,
        "comparisons": comparisons,
        "equivalentBehavior": equivalence,
        "incompleteGroups": incomplete,
    }
