"""Selection of the final ADAPTIVE configuration on validation (decision 004).

    python -m ml_service.analysis.select_adaptive sensitivity --run <id>
    python -m ml_service.analysis.select_adaptive select-k --f1 <id>
    python -m ml_service.analysis.select_adaptive f3-request --k <K> [--submit]
    python -m ml_service.analysis.select_adaptive select --f3 <id> --k <K>

Every command reads completed validation runs through the backend API (the run IDs are always
given explicitly) and the validation label file, and writes its full result to
``artifacts/analysis/selection/``. The test split is never read.

* ``sensitivity``: every configuration of a run in every scenario, against FULL_ACQUISITION, with the
  quality criterion and the Pareto front (F1 and F2 are screening runs and are reported this way).
* ``select-k`` (step 1, F1): the smallest K in {25, 50, 100, 200} that is practically equal to every
  larger K in ROC-AUC, log loss, cost and simulated time and agrees in its decisions on at least 95%
  of units, for every cost weight and every F1 scenario; K = 200 if no smaller K does.
* ``f3-request``: the F3 run (the 16 weight pairs at the selected K and FULL_ACQUISITION on the eight
  common scenarios); with ``--submit`` it is created in the backend.
* ``select`` (steps 3 to 6, F3): eligibility, robustness, the deterministic ranking, the fallback if
  no candidate is eligible (with the cheapest candidate within ROC-AUC losses of 0.01, 0.02 and 0.05),
  and the Pareto fronts.

Ranking (step 4) within each group of eligible candidates with the same number of failing scenarios:
the cost reference is the lowest point-estimate mean cost in default-v1; the cost-equivalent set is
every candidate practically equal to it; within it the time reference is the lowest mean simulated
time over the three latency scenarios and the time-equivalent set is formed the same way; within that
the lowest log loss, then the highest ROC-AUC in default-v1 define the quality sets; the remaining
candidate with the smallest (cost weight, time weight, configuration key) is chosen. The ranking
repeats this on the remaining candidates. Every tie is broken by the configuration key, so the result
does not depend on the order in which candidates are listed.
"""

from __future__ import annotations

import argparse
import json
import sys
from dataclasses import dataclass
from pathlib import Path

from ml_service.data.prepare import LABELS_DIR
from ml_service.evaluation.client import BackendClient
from ml_service.evaluation.compare import MARGINS, RunComparison
from ml_service.evaluation.evaluate import DEFAULT_SAMPLES, DEFAULT_SEED, EvaluationError
from ml_service.evaluation.labels import load_labels
from ml_service.paths import artifacts_dir as default_artifacts_dir
from ml_service.paths import data_dir as default_data_dir

PRIMARY = "default-v1"
LATENCY = ("repayment-latency-1s-v1", "repayment-latency-3s-v1", "repayment-latency-10s-v1")
F1_SCENARIOS = (PRIMARY, "costly-repayment-v1", "repayment-unavailable-v1")
COMMON = F1_SCENARIOS + LATENCY + ("repayment-failure-30-v1", "repayment-timeouts-v1")
K_VALUES = (25, 50, 100, 200)
F1_COST = (0.0, 0.0025, 0.005, 0.01, 0.02, 0.04, 0.08)
F1_TIME = 0.005
F2_COST = (0.0025, 0.01, 0.04)
F2_TIME = (0.0, 0.005, 0.02, 0.05)
AGREEMENT = 0.95
AUC_TOLERANCE = -0.01
LOG_LOSS_TOLERANCE = 0.01
AUC_LOSS_LEVELS = (0.01, 0.02, 0.05)
REPORTED = ("rocAuc", "logLoss", "prAuc", "brier", "cost", "simulatedMs", "attempts")
RESOURCES = ("cost", "simulatedMs")


@dataclass(frozen=True)
class Config:
    index: int
    key: str
    k: int
    cost_weight: float
    time_weight: float


def candidate_pairs() -> list[tuple[float, float]]:
    """The 16 distinct (cost weight, time weight) pairs of F1 and F2."""
    pairs = {(c, F1_TIME) for c in F1_COST} | {(c, t) for c in F2_COST for t in F2_TIME}
    return sorted(pairs)


def adaptive_configs(run: dict) -> list[Config]:
    configs = []
    for p in run["policies"]:
        if p["family"] != "ADAPTIVE" or p.get("budget"):
            continue
        q = p["parameters"]
        configs.append(Config(p["index"], p["key"], int(q["sampleSize"]), float(q["costWeightBitsPerUnit"]),
                              float(q["latencyWeightBitsPerSecond"])))
    return sorted(configs, key=lambda c: c.key)


def full_reference(run: dict) -> int:
    full = [p["index"] for p in run["policies"] if p["family"] == "FULL_ACQUISITION" and not p.get("budget")]
    if len(full) != 1:
        raise EvaluationError(f"Run {run['id']} needs exactly one FULL_ACQUISITION without a budget, has {len(full)}")
    return full[0]


def scenario_indices(cmp: RunComparison, names: tuple[str, ...]) -> list[int]:
    missing = [n for n in names if n not in cmp.scenario_index]
    if missing:
        raise EvaluationError(f"Run {cmp.run['id']} lacks the scenarios {missing}")
    return [cmp.scenario_index[n] for n in names]


def provenance(run: dict) -> dict:
    return {k: run[k] for k in ("id", "name", "datasetSplit", "recordCount", "featureConfigVersion", "modelVersion",
                                "referenceVersion", "codeVersion", "configHash", "startedAt", "finishedAt")}


def _diff(cmp: RunComparison, a: int, b: int, scenarios: list[int], name: str) -> dict:
    d = cmp.difference(a, b, scenarios, name)
    return {"difference": d.difference, "low": d.low, "high": d.high}


def quality_check(cmp: RunComparison, policy: int, full: int, scenario: int) -> dict:
    ok, detail = cmp.meets_quality_criterion(policy, full, scenario)
    return {"meetsCriterion": ok, **detail}


def pareto(points: dict[str, tuple[float, float]]) -> list[str]:
    """Keys not dominated in (resource lower, ROC-AUC higher); point estimates."""
    front = []
    for key, (resource, auc) in points.items():
        dominated = any(r2 <= resource and a2 >= auc and (r2 < resource or a2 > auc)
                        for k2, (r2, a2) in points.items() if k2 != key)
        if not dominated:
            front.append(key)
    return sorted(front)


# --- Sensitivity (any run) --------------------------------------------------------------------

def sensitivity(cmp: RunComparison) -> dict:
    full = full_reference(cmp.run)
    configs = adaptive_configs(cmp.run)
    keys = {full: cmp.policy_key[full], **{c.index: c.key for c in configs}}
    scenarios = sorted(cmp.scenario_index.items(), key=lambda x: x[1])
    rows, fronts = [], {}
    for name, s in scenarios:
        for c in configs:
            rows.append({"scenarioId": name, "policyKey": c.key, "sampleSize": c.k, "costWeight": c.cost_weight,
                         "timeWeight": c.time_weight,
                         "metrics": {m: cmp.metric(c.index, [s], m) for m in REPORTED},
                         "againstFull": {m: _diff(cmp, c.index, full, [s], m) for m in REPORTED},
                         "quality": quality_check(cmp, c.index, full, s)})
        rows.append({"scenarioId": name, "policyKey": keys[full], "reference": True,
                     "metrics": {m: cmp.metric(full, [s], m) for m in REPORTED}})
        fronts[name] = {r: pareto({keys[i]: (cmp.metric(i, [s], r), cmp.metric(i, [s], "rocAuc")) for i in keys})
                        for r in RESOURCES}
    return {"run": provenance(cmp.run), "rows": rows, "paretoFront": fronts}


# --- Step 1: K (F1) ---------------------------------------------------------------------------

def select_k(cmp: RunComparison) -> dict:
    grid = {(c.k, c.cost_weight): c for c in adaptive_configs(cmp.run) if c.time_weight == F1_TIME}
    missing = [(k, w) for k in K_VALUES for w in F1_COST if (k, w) not in grid]
    if missing:
        raise EvaluationError(f"F1 lacks the configurations (K, cost weight) {missing}")
    scenarios = list(zip(F1_SCENARIOS, scenario_indices(cmp, F1_SCENARIOS), strict=True))
    checks, satisfied = [], {}
    for k in K_VALUES[:-1]:
        ok_k = True
        for larger in (x for x in K_VALUES if x > k):
            for w in F1_COST:
                a, b = grid[(k, w)].index, grid[(larger, w)].index
                for name, s in scenarios:
                    metrics = {}
                    for m in ("rocAuc", "logLoss", "cost", "simulatedMs"):
                        reference = cmp.metric(b, [s], m)
                        width = MARGINS[m].width(reference)
                        metrics[m] = {**_diff(cmp, a, b, [s], m), "reference": reference, "margin": width,
                                      "practicallyEqual": cmp.practically_equal(a, b, [s], m)}
                    agreement = cmp.decision_agreement(a, b, s)
                    ok = all(v["practicallyEqual"] for v in metrics.values()) and agreement >= AGREEMENT
                    ok_k &= ok
                    checks.append({"k": k, "largerK": larger, "costWeight": w, "scenarioId": name,
                                   "metrics": metrics, "decisionAgreement": agreement, "ok": ok})
        satisfied[k] = ok_k
    plateau = [k for k in K_VALUES[:-1] if satisfied[k]]
    selected = plateau[0] if plateau else K_VALUES[-1]
    return {"run": provenance(cmp.run), "rule": "smallest K practically equal to every larger tested K with decision"
            " agreement >= 0.95 in every cost weight and F1 scenario; K = 200 if none", "satisfied":
            {str(k): v for k, v in satisfied.items()}, "selectedK": selected, "fallback": not plateau,
            "checks": checks}


# --- F3 request -------------------------------------------------------------------------------

def f3_request(k: int) -> dict:
    policies = [{"policyId": "ADAPTIVE", "policyParameters": {"sampleSize": k, "costWeightBitsPerUnit": c,
                                                              "latencyWeightBitsPerSecond": t}}
                for c, t in candidate_pairs()]
    policies.append({"policyId": "FULL_ACQUISITION"})
    return {"name": f"WP-F3 common scenarios at K = {k}, with full acquisition (validation)",
            "records": {"mode": "ALL"}, "replicates": 5, "scenarioIds": list(COMMON), "policies": policies}


# --- Steps 3 to 6 (F3) ------------------------------------------------------------------------

def _choose(cmp: RunComparison, remaining: list[Config], primary: int, latency: list[int]) -> tuple[Config, dict]:
    """One application of the step-4 rule; every set is defined against one fixed reference."""
    remaining = sorted(remaining, key=lambda c: c.key)

    def equal_set(pool, reference, scenarios, metric):
        return [c for c in pool if c is reference or cmp.practically_equal(c.index, reference.index, scenarios, metric)]

    cost_ref = min(remaining, key=lambda c: (cmp.metric(c.index, [primary], "cost"), c.key))
    cost_set = equal_set(remaining, cost_ref, [primary], "cost")
    time_ref = min(cost_set, key=lambda c: (cmp.metric(c.index, latency, "simulatedMs"), c.key))
    time_set = equal_set(cost_set, time_ref, latency, "simulatedMs")
    loss_ref = min(time_set, key=lambda c: (cmp.metric(c.index, [primary], "logLoss"), c.key))
    loss_set = equal_set(time_set, loss_ref, [primary], "logLoss")
    auc_ref = min(loss_set, key=lambda c: (-cmp.metric(c.index, [primary], "rocAuc"), c.key))
    auc_set = equal_set(loss_set, auc_ref, [primary], "rocAuc")
    chosen = min(auc_set, key=lambda c: (c.cost_weight, c.time_weight, c.key))
    keys = lambda pool: [c.key for c in pool]  # noqa: E731
    return chosen, {"costReference": cost_ref.key, "costEquivalent": keys(cost_set), "timeReference": time_ref.key,
                    "timeEquivalent": keys(time_set), "logLossReference": loss_ref.key,
                    "logLossEquivalent": keys(loss_set), "rocAucReference": auc_ref.key,
                    "rocAucEquivalent": keys(auc_set)}


def rank(cmp: RunComparison, candidates: list[Config], failing: dict[str, int], primary: int,
         latency: list[int]) -> list[dict]:
    """The full ranking of eligible candidates: groups by number of failing scenarios, step 4 within each."""
    ranking = []
    for count in sorted(set(failing[c.key] for c in candidates)):
        remaining = [c for c in candidates if failing[c.key] == count]
        while remaining:
            chosen, trace = _choose(cmp, remaining, primary, latency)
            ranking.append({"policyKey": chosen.key, "failingScenarios": count, "trace": trace})
            remaining = [c for c in remaining if c.key != chosen.key]
    return ranking


def fallback_order(cmp: RunComparison, candidates: list[Config], full: int, primary: int) -> list[str]:
    """Step 5: smallest ROC-AUC loss against FULL_ACQUISITION, then smaller log-loss difference, then cost."""
    def order(c):
        auc = cmp.difference(c.index, full, [primary], "rocAuc").difference
        loss = cmp.difference(c.index, full, [primary], "logLoss").difference
        return -auc, loss, cmp.metric(c.index, [primary], "cost"), c.key
    return [c.key for c in sorted(candidates, key=order)]


def cheapest_within_auc_loss(cmp: RunComparison, candidates: list[Config], full: int, primary: int) -> dict:
    """For each ROC-AUC loss level: the cheapest candidate whose point-estimate loss against FULL_ACQUISITION in
    default-v1 is at most that level (shows what each level of quality loss buys)."""
    out = {}
    for level in AUC_LOSS_LEVELS:
        within = [c for c in candidates if cmp.difference(c.index, full, [primary], "rocAuc").difference >= -level]
        best = min(within, key=lambda c: (cmp.metric(c.index, [primary], "cost"), c.key), default=None)
        out[str(level)] = None if best is None else {"policyKey": best.key,
                                                     "cost": cmp.metric(best.index, [primary], "cost")}
    return out


def select(cmp: RunComparison, k: int) -> dict:
    full = full_reference(cmp.run)
    configs = adaptive_configs(cmp.run)
    pairs = sorted((c.cost_weight, c.time_weight) for c in configs)
    if pairs != candidate_pairs() or any(c.k != k for c in configs):
        raise EvaluationError(f"F3 must hold exactly the 16 weight pairs at K = {k}")
    indices = dict(zip(COMMON, scenario_indices(cmp, COMMON), strict=True))
    primary, latency = indices[PRIMARY], [indices[n] for n in LATENCY]
    quality = {c.key: {n: quality_check(cmp, c.index, full, s) for n, s in indices.items()} for c in configs}
    failing = {key: [n for n, q in per.items() if not q["meetsCriterion"]] for key, per in quality.items()}
    eligible = [c for c in configs if quality[c.key][PRIMARY]["meetsCriterion"]]
    candidates_table = [{"policyKey": c.key, "costWeight": c.cost_weight, "timeWeight": c.time_weight,
                         "eligible": c in eligible, "failingScenarios": failing[c.key],
                         "defaultMetrics": {m: cmp.metric(c.index, [primary], m) for m in REPORTED},
                         "latencyMeanSimulatedMs": cmp.metric(c.index, latency, "simulatedMs"),
                         "quality": quality[c.key]} for c in configs]
    if eligible:
        ranking = rank(cmp, eligible, {key: len(v) for key, v in failing.items()}, primary, latency)
        selected, criterion_met = ranking[0]["policyKey"], True
    else:
        ranking = [{"policyKey": key, "fallback": True} for key in fallback_order(cmp, configs, full, primary)]
        selected, criterion_met = ranking[0]["policyKey"], False
    return {"run": provenance(cmp.run), "k": k, "fullReference": cmp.policy_key[full],
            "qualityCriterionMet": criterion_met,
            "note": None if criterion_met else "No configuration met the quality criterion in default-v1; the"
                    " fallback was applied and quality preservation was not demonstrated.",
            "selected": selected, "runnersUp": [r["policyKey"] for r in ranking[1:4]], "ranking": ranking,
            "robust": [c.key for c in eligible if not failing[c.key]],
            "cheapestWithinAucLoss": cheapest_within_auc_loss(cmp, configs, full, primary),
            "candidates": candidates_table,
            "sensitivity": sensitivity(cmp)}


# --- Command line -----------------------------------------------------------------------------

def _comparison(client: BackendClient, run_id: str, labels_dir: Path, samples: int, seed: int) -> RunComparison:
    run = client.run(run_id)
    labels, _ = load_labels(labels_dir, run["datasetSplit"])
    return RunComparison(run, client.results(run_id), labels, samples, seed)


def _write(out_dir: Path, name: str, payload: dict) -> Path:
    out_dir.mkdir(parents=True, exist_ok=True)
    path = out_dir / name
    path.write_text(json.dumps(payload, indent=2), encoding="utf-8")
    return path


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("sensitivity", "select-k", "f3-request", "select"):
        p = sub.add_parser(name)
        p.add_argument("--backend", default="http://localhost:8080")
        p.add_argument("--labels-dir", type=Path, default=default_data_dir() / LABELS_DIR)
        p.add_argument("--out", type=Path, default=default_artifacts_dir() / "analysis" / "selection")
        p.add_argument("--samples", type=int, default=DEFAULT_SAMPLES)
        p.add_argument("--seed", type=int, default=DEFAULT_SEED)
    sub.choices["sensitivity"].add_argument("--run", required=True)
    sub.choices["select-k"].add_argument("--f1", required=True)
    sub.choices["f3-request"].add_argument("--k", type=int, required=True, choices=K_VALUES)
    sub.choices["f3-request"].add_argument("--submit", action="store_true")
    sub.choices["select"].add_argument("--f3", required=True)
    sub.choices["select"].add_argument("--k", type=int, required=True, choices=K_VALUES)
    args = parser.parse_args(argv)
    client = BackendClient(args.backend)
    try:
        if args.command == "f3-request":
            body = f3_request(args.k)
            if args.submit:
                run = client.create_run(body)
                print(f"F3 run {run['id']} {run['status']} ({run['totalUnits']} units)")
            else:
                print(json.dumps(body, indent=2))
            return 0
        if args.command == "sensitivity":
            payload = sensitivity(_comparison(client, args.run, args.labels_dir, args.samples, args.seed))
            print(f"Written to {_write(args.out, f'sensitivity-{args.run}.json', payload)}")
        elif args.command == "select-k":
            payload = select_k(_comparison(client, args.f1, args.labels_dir, args.samples, args.seed))
            print(f"Plateau criterion per K: {payload['satisfied']}; selected K = {payload['selectedK']}"
                  + (" (fallback)" if payload["fallback"] else ""))
            print(f"Written to {_write(args.out, f'select-k-{args.f1}.json', payload)}")
        else:
            payload = select(_comparison(client, args.f3, args.labels_dir, args.samples, args.seed), args.k)
            print(f"Selected: {payload['selected']} (quality criterion met: {payload['qualityCriterionMet']})")
            print(f"Runners-up: {payload['runnersUp']}")
            print(f"Written to {_write(args.out, f'select-{args.f3}.json', payload)}")
    except EvaluationError as e:
        print(f"Cannot select: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
