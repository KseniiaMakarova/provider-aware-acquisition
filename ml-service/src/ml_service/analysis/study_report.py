"""Tables, figures and provenance of the validation study (WP-G), from its completed, evaluated runs.

    python -m ml_service.analysis.study_report [--out experiments/validation]

Reads the study file (``experiments/validation/study.json``: the runs and the matched threshold), every
current run through the backend API (configuration, unit results, evaluation, operational summary) and
the validation label file, and writes aggregate tables (CSV and JSON), SVG figures and provenance. The
definitions are those of decision 005; the comparisons use the evaluator's rules (``RunComparison``:
paired bootstrap over records, one set of weights per run, metrics per replicate then averaged).

What is written (all aggregates; no record IDs, per-record predictions or labels):

* ``configurations``: every configuration in every scenario, with intervals and differences from
  FULL_ACQUISITION; the quality criterion is stated for the selected ADAPTIVE configuration only.
* ``primary-comparisons``: the selected ADAPTIVE against FULL_ACQUISITION (with the quality criterion),
  against REPAYMENT_FIRST and against SIMPLE_THRESHOLD at the threshold matched by cost in default-v1.
* ``secondary-comparison``: the selected ADAPTIVE with a one-call budget against REPAYMENT_FIRST (an
  equal attempt-budget comparison), with the resources both actually used.
* ``operations``: provider use, stop reasons and real processing time (kept apart from simulated time).
* ``equivalent-behavior``, ``replicate-variation``, ``pareto``, ``subgroups`` and the figures.

Subgroups are descriptive. They are defined per record, the same for every strategy compared (the provider
with the highest estimated EIG at the first decision is reported separately from the provider actually
called first, which also depends on prices and the stopping rule), and
label-based metrics are given only for groups of at least 100 records (no ROC-AUC or PR-AUC when a
group has one class; flagged as unstable below 20 records of either class).
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import subprocess
import sys
from collections import defaultdict
from pathlib import Path

import numpy as np

from ml_service.analysis.select_adaptive import pareto
from ml_service.analysis.study_matrix import (
    BUDGETED_ADAPTIVE,
    PRIMARY,
    SELECTED_ADAPTIVE,
    STOCHASTIC,
    STUDY_DIR,
    THRESHOLD_TOLERANCE,
    current_runs,
    label_of,
    load_study,
    threshold_label,
)
from ml_service.config import load_feature_config
from ml_service.data.prepare import LABELS_DIR
from ml_service.evaluation.client import BackendClient
from ml_service.evaluation.compare import RunComparison
from ml_service.evaluation.evaluate import DEFAULT_SAMPLES, DEFAULT_SEED, EvaluationError
from ml_service.evaluation.labels import load_labels
from ml_service.evaluation.metrics import QUALITY, bootstrap_weights
from ml_service.paths import REPO_ROOT
from ml_service.paths import data_dir as default_data_dir

ANALYSIS_VERSION = "study-v1"
MIN_GROUP = 100
UNSTABLE_CLASS = 20
TABLE_METRICS = ("rocAuc", "prAuc", "logLoss", "brier", "cost", "simulatedMs", "attempts", "acquisitions",
                 "failures", "timeouts")
COMPARED = ("rocAuc", "logLoss", "cost", "simulatedMs", "prAuc", "brier")


NOTES = {
    "realProcessingTime": "realProcessingUsMean in the operations table is the real time per unit inside a run. A run"
                          " caches predictions and value estimates, so the configurations that compute them first pay for"
                          " all others; it is not comparable between configurations and is not a provider response time."
                          " Real performance is measured separately, without the cache.",
    "subgroups": "Descriptive, not causal; the same records for every strategy compared.",
    "split": "Validation split only; not a held-out assessment.",
}


class StudyError(ValueError):
    """The study's runs cannot be reported (missing run, configuration, evaluation or threshold)."""


def _family(label: str) -> str:
    return label.split(" ")[0]


class ScenarioView:
    """One scenario of one run: the comparison object, labels and the stored evaluation and summary."""

    def __init__(self, scenario: str, cmp: RunComparison, evaluation: dict, summary: dict, initial: dict[str, float],
                 highest_eig: dict[str, str]):
        self.scenario = scenario
        self.cmp = cmp
        self.index = cmp.scenario_index[scenario]
        self.labels = {p["index"]: label_of(p) for p in cmp.run["policies"]}
        self.by_label = {v: k for k, v in self.labels.items()}
        if len(self.by_label) != len(self.labels):
            raise StudyError(f"run {cmp.run['id']} has two configurations with the same study label")
        self.evaluation = evaluation
        self.summary = summary
        self.initial = initial
        self.highest_eig = highest_eig

    def policy(self, label: str) -> int:
        if label not in self.by_label:
            raise StudyError(f"run {self.cmp.run['id']} lacks {label}")
        return self.by_label[label]


# --- Tables -----------------------------------------------------------------------------------

def _interval(d) -> dict:
    return {"difference": d.difference, "low": d.low, "high": d.high}


def criterion(view: ScenarioView, label: str) -> dict:
    ok, detail = view.cmp.meets_quality_criterion(view.policy(label), view.policy("FULL_ACQUISITION"), view.index)
    return {"meetsCriterion": ok, **detail}


def configuration_rows(view: ScenarioView) -> list[dict]:
    groups = {g["policyIndex"]: g for g in view.evaluation["groups"] if g["scenarioIndex"] == view.index}
    diffs = {c["policyIndex"]: c["differences"] for c in view.evaluation["comparisons"]
             if c["scenarioIndex"] == view.index}
    full = groups[view.policy("FULL_ACQUISITION")]["metrics"]
    rows = []
    for index, label in sorted(view.labels.items()):
        if index not in groups:
            raise StudyError(f"{label} in {view.scenario} has no evaluation (incomplete group?)")
        g = groups[index]
        row = {"scenarioId": view.scenario, "configuration": label, "family": _family(label),
               "policyKey": g["policyKey"], "replicates": g["replicates"], "metrics": g["metrics"],
               "againstFull": diffs.get(index),
               "relativeToFull": {m: (g["metrics"][m]["value"] / full[m]["value"] if full[m]["value"] else None)
                                  for m in ("cost", "simulatedMs")}}
        if label == SELECTED_ADAPTIVE:
            row["qualityCriterion"] = criterion(view, label)
        rows.append(row)
    return rows


def primary_comparisons(view: ScenarioView, matched: str, matched_in_default: bool) -> list[dict]:
    selected = view.policy(SELECTED_ADAPTIVE)
    rows = []
    for name, other in (("vs FULL_ACQUISITION", "FULL_ACQUISITION"), ("vs REPAYMENT_FIRST", "REPAYMENT_FIRST"),
                        ("vs SIMPLE_THRESHOLD (closest cost in default-v1)", matched)):
        b = view.policy(other)
        row = {"scenarioId": view.scenario, "comparison": name, "configuration": SELECTED_ADAPTIVE, "other": other,
               "differences": {m: _interval(view.cmp.difference(selected, b, [view.index], m)) for m in COMPARED}}
        if other == "FULL_ACQUISITION":
            row["qualityCriterion"] = criterion(view, SELECTED_ADAPTIVE)
        if other == matched:
            row["costMatchedInDefault"] = matched_in_default
            row["costDifference"] = row["differences"]["cost"]["difference"]
        rows.append(row)
    return rows


def secondary_comparison(view: ScenarioView) -> dict:
    a, b = view.policy(BUDGETED_ADAPTIVE), view.policy("REPAYMENT_FIRST")
    used = {label: {m: view.cmp.metric(view.policy(label), [view.index], m)
                    for m in ("attempts", "acquisitions", "cost", "simulatedMs", "rocAuc", "logLoss")}
            for label in (BUDGETED_ADAPTIVE, "REPAYMENT_FIRST")}
    return {"scenarioId": view.scenario, "comparison": "equal attempt budget (at most one call)",
            "configuration": BUDGETED_ADAPTIVE, "other": "REPAYMENT_FIRST", "values": used,
            "differences": {m: _interval(view.cmp.difference(a, b, [view.index], m)) for m in COMPARED}}


def pareto_fronts(view: ScenarioView) -> dict:
    fronts = {}
    for resource in ("cost", "simulatedMs"):
        points = {label: (view.cmp.metric(i, [view.index], resource), view.cmp.metric(i, [view.index], "rocAuc"))
                  for i, label in view.labels.items()}
        fronts[resource] = {"front": pareto(points), "points": points}
    return fronts


def operation_rows(view: ScenarioView) -> list[dict]:
    rows = []
    for g in view.summary["groups"]:
        if g["scenarioIndex"] != view.index:
            continue
        s = g["summary"]
        rows.append({"scenarioId": view.scenario, "configuration": view.labels[g["policyIndex"]],
                     "providers": s["providers"], "stopReasons": s["stopReasons"],
                     "cost": s["cost"], "simulatedMs": s["simulatedMs"],
                     "realProcessingUsMean": s["executionUsMean"]})
    return sorted(rows, key=lambda r: r["configuration"])


def equivalence_rows(view: ScenarioView) -> list[dict]:
    return [{"scenarioId": view.scenario, "configurations": [view.labels[i] for i in e["policyIndices"]]}
            for e in view.evaluation["equivalentBehavior"] if e["scenarioIndex"] == view.index]


def replicate_rows(view: ScenarioView) -> list[dict]:
    rows = []
    for g in view.evaluation["groups"]:
        if g["scenarioIndex"] != view.index or g["replicates"] < 2:
            continue
        rows.append({"scenarioId": view.scenario, "configuration": view.labels[g["policyIndex"]],
                     "replicates": g["replicates"],
                     "replicateSd": {m: g["metrics"][m]["replicateSd"] for m in TABLE_METRICS}})
    return sorted(rows, key=lambda r: r["configuration"])


# --- Subgroups --------------------------------------------------------------------------------

def _entropy(p: np.ndarray) -> np.ndarray:
    q = np.clip(p, 1e-15, 1 - 1e-15)
    return -(q * np.log2(q) + (1 - q) * np.log2(1 - q))


def memberships(view: ScenarioView) -> dict[str, dict[str, list[int]]]:
    """Subgroup definitions -> group name -> column indices into the run's records (the same for every
    strategy). Path-based groups only in deterministic scenarios, where a record has one path."""
    records = view.cmp.records
    selected = view.policy(SELECTED_ADAPTIVE)
    out: dict[str, dict[str, list[int]]] = {}

    p0 = np.array([view.initial[r] for r in records])
    order = np.argsort(_entropy(p0), kind="stable")
    quintile = np.empty(len(records), dtype=int)
    quintile[order] = np.arange(len(records)) * 5 // len(records)
    out["initial-uncertainty quintile"] = {f"Q{q + 1}": list(np.flatnonzero(quintile == q)) for q in range(5)}

    replicates = view.cmp.group(selected, view.index).replicates
    first: dict[str, list[int]] = defaultdict(list)
    for i, r in enumerate(records):
        calls = {(view.cmp.path(selected, view.index, r, k)[0] or (("none", ""),))[0][0]
                 for k in range(1, replicates + 1)}
        if len(calls) != 1:
            raise StudyError(f"the first call of {SELECTED_ADAPTIVE} differs between replicates in {view.scenario}")
        first[calls.pop()].append(i)
    out["adaptive first call"] = dict(sorted(first.items()))

    highest: dict[str, list[int]] = defaultdict(list)
    for i, r in enumerate(records):
        highest[view.highest_eig[r]].append(i)
    out["highest EIG at the first decision"] = dict(sorted(highest.items()))

    if view.scenario not in STOCHASTIC:
        repayment = view.policy("REPAYMENT_FIRST")
        path: dict[str, list[int]] = defaultdict(list)
        agree: dict[str, list[int]] = defaultdict(list)
        for i, r in enumerate(records):
            steps, _ = view.cmp.path(selected, view.index, r, 1)
            path[" > ".join(p for p, _ in steps) or "none"].append(i)
            # The providers called and their outcomes; the stop reasons differ by design (a budget against
            # an insufficient benefit) and are not part of the path.
            same = view.cmp.path(repayment, view.index, r, 1)[0] == steps
            agree["same path" if same else "different path"].append(i)
        out["adaptive path"] = dict(sorted(path.items()))
        out["adaptive vs repayment first"] = dict(sorted(agree.items()))
    return out


def _subset_metric(view: ScenarioView, policy: int, cols: np.ndarray, weights: np.ndarray, name: str) -> np.ndarray:
    """(replicates, samples) values of one metric on a subset of records."""
    g = view.cmp.group(policy, view.index)
    y = view.cmp.y[cols]
    if name in QUALITY:
        return np.stack([QUALITY[name](y, g.probabilities[k, cols], weights) for k in range(g.replicates)])
    values = g.operational[name]
    return np.stack([(weights @ values[k, cols]) / weights.sum(axis=1) for k in range(g.replicates)])


def _paired(a: np.ndarray, b: np.ndarray) -> np.ndarray:
    replicates = max(len(a), len(b))
    pick = lambda x, k: x[0] if len(x) == 1 else x[k]  # noqa: E731
    return np.mean([pick(a, k) - pick(b, k) for k in range(replicates)], axis=0)


def subgroup_rows(view: ScenarioView, matched: str, samples: int = DEFAULT_SAMPLES,
                  seed: int = DEFAULT_SEED) -> list[dict]:
    strategies = {"SELECTED": SELECTED_ADAPTIVE, "FULL_ACQUISITION": "FULL_ACQUISITION",
                  "REPAYMENT_FIRST": "REPAYMENT_FIRST", "THRESHOLD": matched}
    rows = []
    for definition, groups in memberships(view).items():
        for name, members in groups.items():
            cols = np.array(members, dtype=int)
            n = len(cols)
            row = {"scenarioId": view.scenario, "definition": definition, "group": name, "records": n,
                   "strategies": {}}
            ones = np.ones((1, n))
            for key, label in strategies.items():
                policy = view.policy(label)
                ops = {m: float(_subset_metric(view, policy, cols, ones, m).mean()) for m in ("cost", "simulatedMs")}
                row["strategies"][label] = ops
            if n < MIN_GROUP:
                row["suppressed"] = f"fewer than {MIN_GROUP} records: no label-based metrics"
                rows.append(row)
                continue
            positives = int(view.cmp.y[cols].sum())
            negatives = n - positives
            both = positives > 0 and negatives > 0
            row.update({"positives": positives, "negatives": negatives,
                        "unstable": min(positives, negatives) < UNSTABLE_CLASS})
            names = ("rocAuc", "prAuc", "logLoss", "brier") if both else ("logLoss", "brier")
            if not both:
                row["note"] = "one outcome class only: no ROC-AUC or PR-AUC"
            for label in strategies.values():
                policy = view.policy(label)
                row["strategies"][label].update(
                    {m: float(_subset_metric(view, policy, cols, ones, m).mean()) for m in names})
            weights = bootstrap_weights(n, samples, seed)
            selected = view.policy(SELECTED_ADAPTIVE)
            row["differences"] = {}
            for other in ("FULL_ACQUISITION", "REPAYMENT_FIRST"):
                b = view.policy(other)
                diffs = {}
                for m in [x for x in ("rocAuc", "logLoss") if x in names]:
                    point = float(_paired(_subset_metric(view, selected, cols, ones, m),
                                          _subset_metric(view, b, cols, ones, m))[0])
                    boot = _paired(_subset_metric(view, selected, cols, weights, m),
                                   _subset_metric(view, b, cols, weights, m))
                    low, high = np.nanpercentile(boot, [2.5, 97.5])
                    diffs[m] = {"difference": point, "low": float(low), "high": float(high)}
                row["differences"][f"{SELECTED_ADAPTIVE} - {other}"] = diffs
            rows.append(row)
    return rows


# --- Figures ----------------------------------------------------------------------------------

def figures(view: ScenarioView, fronts: dict) -> dict[str, str]:
    from ml_service.analysis.svg import Point, scatter

    out = {}
    for resource, axis in (("cost", "mean cost per record (units)"), ("simulatedMs", "mean simulated time (ms)")):
        points = [Point(x, y, label, _family(label)) for label, (x, y) in fronts[resource]["points"].items()]
        name = "quality-cost" if resource == "cost" else "quality-time"
        out[f"figures/{name}-{view.scenario}.svg"] = scatter(
            points, fronts[resource]["front"], f"{view.scenario}: ROC-AUC against {axis.split(' (')[0]}",
            axis, "ROC-AUC (validation)")
    return out


# --- Whole study ------------------------------------------------------------------------------

def _flat(prefix: str, value, out: dict) -> None:
    if isinstance(value, dict):
        for k, v in value.items():
            _flat(f"{prefix}.{k}" if prefix else k, v, out)
    elif isinstance(value, list):
        out[prefix] = json.dumps(value)
    else:
        out[prefix] = value


def _csv(rows: list[dict]) -> str:
    flat = []
    for r in rows:
        f: dict = {}
        _flat("", r, f)
        flat.append(f)
    columns = list(dict.fromkeys(k for f in flat for k in f))
    from io import StringIO
    buffer = StringIO()
    writer = csv.DictWriter(buffer, fieldnames=columns, lineterminator="\n")
    writer.writeheader()
    for f in flat:
        writer.writerow({k: ("" if v is None else v) for k, v in f.items()})
    return buffer.getvalue()


def matched_threshold(study: dict) -> tuple[str, bool]:
    h = study.get("matchedThreshold")
    checks = study.get("thresholdChecks") or []
    if h is None or not checks:
        raise StudyError("the threshold grid has not been settled by the cost-only check")
    return threshold_label(float(h)), abs(checks[-1]["costDifference"]) <= THRESHOLD_TOLERANCE


class Collector:
    """Outputs gathered one scenario at a time, so a run's results can be released after its scenarios."""

    def __init__(self, study: dict, samples: int = DEFAULT_SAMPLES, seed: int = DEFAULT_SEED):
        self.matched, self.in_default = matched_threshold(study)
        self.samples, self.seed = samples, seed
        self.tables: dict[str, list] = defaultdict(list)
        self.files: dict[str, str] = {}
        self.fronts: dict[str, dict] = {}

    def add(self, view: ScenarioView) -> None:
        self.tables["configurations"].extend(configuration_rows(view))
        self.tables["primary-comparisons"].extend(primary_comparisons(view, self.matched, self.in_default))
        self.tables["secondary-comparison"].append(secondary_comparison(view))
        self.tables["operations"].extend(operation_rows(view))
        self.tables["equivalent-behavior"].extend(equivalence_rows(view))
        self.tables["replicate-variation"].extend(replicate_rows(view))
        self.tables["subgroups"].extend(subgroup_rows(view, self.matched, self.samples, self.seed))
        fronts = pareto_fronts(view)
        self.fronts[view.scenario] = {r: f["front"] for r, f in fronts.items()}
        self.files.update(figures(view, fronts))

    def files_with(self, provenance: dict) -> dict[str, str]:
        return assemble(self, provenance)


def build(study: dict, views: list[ScenarioView], provenance: dict, samples: int = DEFAULT_SAMPLES,
          seed: int = DEFAULT_SEED) -> dict[str, str]:
    """Every output file of the study: relative path -> text."""
    collector = Collector(study, samples, seed)
    for view in sorted(views, key=lambda v: v.scenario):
        collector.add(view)
    return collector.files_with(provenance)


def assemble(collector: Collector, provenance: dict) -> dict[str, str]:
    files = dict(collector.files)
    tables = {name: sorted(rows, key=lambda r: (r["scenarioId"], r.get("configuration", ""), r.get("definition", ""),
                                                r.get("comparison", "")))
              for name, rows in collector.tables.items()}
    fronts_all = dict(sorted(collector.fronts.items()))
    matched, in_default = collector.matched, collector.in_default
    samples, seed = collector.samples, collector.seed
    for name, rows in tables.items():
        files[f"tables/{name}.json"] = json.dumps(rows, indent=1) + "\n"
        files[f"tables/{name}.csv"] = _csv(rows)
    files["tables/pareto.json"] = json.dumps(fronts_all, indent=1) + "\n"
    files["provenance.json"] = json.dumps({**provenance, "analysisVersion": ANALYSIS_VERSION,
                                           "matchedThreshold": matched, "thresholdCostMatchedInDefault": in_default,
                                           "notes": NOTES,
                                           "subgroups": {"minimumRecords": MIN_GROUP,
                                                         "unstableBelowPerClass": UNSTABLE_CLASS},
                                           "bootstrap": {"samples": samples, "seed": seed}}, indent=2) + "\n"
    return files


def check_scenarios(reported: list[str], expected: tuple[str, ...]) -> None:
    present = sorted(reported)
    if present != sorted(expected):
        raise StudyError(f"scenarios missing from the study runs: {sorted(set(expected) - set(present))}")


def highest_eig_providers(results: list[dict], scenario_index: int, policy_index: int,
                          order: tuple[str, ...]) -> dict[str, str]:
    """Per record, the provider with the highest expected information gain at the selected ADAPTIVE's first
    decision, among the providers it estimated (unavailable or infeasible ones are not estimated). Ties: the
    provider earlier in the configuration order, as in the policy. "none" if no provider was estimated. The
    first decision is taken before any outcome, so it must be the same in every replicate."""
    rank = {p: i for i, p in enumerate(order)}
    out: dict[str, str] = {}
    seen_estimates = False
    for r in results:
        if r["scenarioIndex"] != scenario_index or r["policyIndex"] != policy_index:
            continue
        eig = r.get("firstDecisionEig") or {}
        seen_estimates = seen_estimates or bool(eig)
        best = min(eig, key=lambda p: (-eig[p], rank.get(p, len(rank)), p)) if eig else "none"
        if out.setdefault(r["recordId"], best) != best:
            raise StudyError(f"the first decision of {SELECTED_ADAPTIVE} differs between replicates")
    if out and not seen_estimates:
        raise StudyError("the run stores no first-decision estimates (run made before they were stored?)")
    return out


def initial_probabilities(results: list[dict], scenario_index: int) -> dict[str, float]:
    out: dict[str, float] = {}
    for r in results:
        if r["scenarioIndex"] == scenario_index:
            p = r["initialProbability"]
            if out.setdefault(r["recordId"], p) != p:
                raise StudyError(f"record has two initial probabilities in scenario {scenario_index}")
    return out


def _git(*args: str) -> str:
    try:
        return subprocess.run(["git", *args], cwd=REPO_ROOT, capture_output=True, text=True, check=True).stdout.strip()
    except (OSError, subprocess.CalledProcessError):
        return "unknown"


def main(argv: list[str] | None = None) -> int:
    from ml_service.analysis.study_matrix import SCENARIOS

    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--backend", default="http://localhost:8080")
    parser.add_argument("--labels-dir", type=Path, default=default_data_dir() / LABELS_DIR)
    parser.add_argument("--study-dir", type=Path, default=STUDY_DIR)
    parser.add_argument("--out", type=Path, default=STUDY_DIR)
    parser.add_argument("--samples", type=int, default=DEFAULT_SAMPLES)
    parser.add_argument("--seed", type=int, default=DEFAULT_SEED)
    args = parser.parse_args(argv)

    client = BackendClient(args.backend)
    study = load_study(args.study_dir)
    labels, labels_sha = load_labels(args.labels_dir, "validation")
    runs, reported = [], []
    order = load_feature_config().provider_ids
    try:
        collector = Collector(study, args.samples, args.seed)
        by_run: dict[str, list[str]] = defaultdict(list)
        for scenario, run_id in current_runs(study).items():
            by_run[run_id].append(scenario)
        for run_id, scenarios in sorted(by_run.items()):
            run = client.run(run_id)
            evaluation = client.evaluation(run_id)
            if evaluation.get("status") != "OK" or not evaluation["evaluation"]["complete"]:
                raise StudyError(f"run {run_id} has no complete evaluation")
            if evaluation["evaluation"]["labelsSha256"] != labels_sha:
                raise StudyError(f"run {run_id} was evaluated with another label file")
            results = client.results(run_id)
            cmp = RunComparison(run, results, labels, args.samples, args.seed)
            summary = client.summary(run_id)
            for scenario in sorted(scenarios):
                index = cmp.scenario_index[scenario]
                selected = next(p["index"] for p in run["policies"] if label_of(p) == SELECTED_ADAPTIVE)
                collector.add(ScenarioView(scenario, cmp, evaluation["evaluation"], summary,
                                           initial_probabilities(results, index),
                                           highest_eig_providers(results, index, selected, order)))
                reported.append(scenario)
            del cmp, results  # one run in memory at a time
            runs.append({k: run[k] for k in ("id", "name", "codeVersion", "configHash", "modelVersion",
                                             "referenceVersion", "featureConfigVersion", "recordCount",
                                             "startedAt", "finishedAt")}
                        | {"scenarios": sorted(scenarios), "evaluatorVersion": evaluation["evaluation"]["evaluatorVersion"],
                           "evaluatedAt": evaluation["evaluatedAt"]})
        check_scenarios(reported, SCENARIOS)
        provenance = {"split": "validation", "labelsSha256": labels_sha, "runs": runs,
                      "studyFileSha256": hashlib.sha256((args.study_dir / "study.json").read_bytes()).hexdigest(),
                      "analysisCode": {"commit": _git("rev-parse", "HEAD"),
                                       "uncommittedChanges": bool(_git("status", "--porcelain", "--untracked-files=no",
                                                                          "--", "ml-service", "config")),
                                       "scope": "ml-service and config (the analysis code and its configuration)"}}
        files = collector.files_with(provenance)
    except (StudyError, EvaluationError) as e:
        print(f"Cannot report: {e}", file=sys.stderr)
        return 1
    for name, text in files.items():
        path = args.out / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")
    print(f"Written {len(files)} files to {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
