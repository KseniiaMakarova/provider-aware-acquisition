"""The validation study (WP-G): its configurations, scenarios and runs, and the checks before them.

    python -m ml_service.analysis.study_matrix plan [--preview]
    python -m ml_service.analysis.study_matrix threshold-check [--submit --confirm]
    python -m ml_service.analysis.study_matrix threshold-result --run <id> [--run <id> ...]
    python -m ml_service.analysis.study_matrix submit --group <name> --confirm
    python -m ml_service.analysis.study_matrix replicate-check --run <id>
    python -m ml_service.analysis.study_matrix raise-replicates --scenario <id>

The design is fixed in docs/decisions/005-validation-study.md:

* 27 configurations (``configurations``): the references, every baseline family with attempt budgets
  k = 1 and 2, COST_FIRST with a cost budget of 2 and LATENCY_FIRST with a time budget of 400 ms (synthetic
  operating points), SIMPLE_THRESHOLD over a grid of entropy thresholds, ADAPTIVE over seven cost weights
  at the selected K and time weight, and the selected ADAPTIVE configuration with a one-call budget.
* 21 scenarios in eight runs (``RUN_GROUPS``), so that no run exceeds 1.5 million units. Stochastic
  scenarios have R = 5 replicates (every configuration); a scenario raised to R = 10 by the replicate
  rule is run on its own (``study_runs``).
* Before the runs, the threshold grid is checked with cost only (no labels): it must contain an h whose
  mean cost in default-v1 is within 0.1 of the selected ADAPTIVE configuration's; otherwise it is refined
  by the fixed procedure of ``threshold_coverage``.

``plan`` prints every run with its scenarios and units; ``--preview`` asks the backend to validate each
run request and uses its unit count, which is authoritative. Nothing is started unless ``--confirm`` is
given. The validation split only; the test split is never used here.
"""

from __future__ import annotations

import argparse
import json
import sys
from dataclasses import dataclass
from pathlib import Path

from ml_service.evaluation.client import BackendClient
from ml_service.paths import REPO_ROOT

PRIMARY = "default-v1"
RECORDS = 4500
REPLICATES = 5
MAX_UNITS_PER_RUN = 1_500_000

SELECTED = {"sampleSize": 200, "costWeightBitsPerUnit": 0.005, "latencyWeightBitsPerSecond": 0.005}
ADAPTIVE_COST_WEIGHTS = (0.0, 0.0025, 0.005, 0.01, 0.02, 0.04, 0.08)
THRESHOLDS = (0.5, 0.6, 0.7, 0.8, 0.9)
RANDOM_SEED = 1

# The threshold grid must contain an h whose default-v1 mean cost is this close to the selected ADAPTIVE's.
THRESHOLD_TOLERANCE = 0.1
THRESHOLD_STEP = 0.05  # outward steps when every grid point is on one side
THRESHOLD_MIN_GAP = 0.0125  # no halving below this distance between neighboring thresholds
THRESHOLD_BOUNDS = (0.05, 0.95)

RUN_GROUPS: tuple[tuple[str, tuple[str, ...]], ...] = (
    ("original", ("default-v1", "costly-repayment-v1", "repayment-unavailable-v1", "unreliable-v1")),
    ("cost", ("repayment-cost-2-v1", "repayment-cost-5-v1", "repayment-cost-20-v1", "payment-cost-5-v1")),
    ("latency", ("repayment-latency-1s-v1", "repayment-latency-3s-v1", "repayment-latency-10s-v1")),
    ("availability", ("billing-unavailable-v1", "payment-unavailable-v1", "only-billing-available-v1")),
    ("reliability-a", ("repayment-failure-10-v1", "repayment-failure-30-v1")),
    ("reliability-b", ("repayment-failure-50-v1",)),
    ("timeouts", ("repayment-timeouts-v1", "payment-timeouts-v1")),
    ("combined", ("slow-expensive-repayment-v1", "cheap-alternatives-v1")),
)
SCENARIOS = tuple(s for _, group in RUN_GROUPS for s in group)
# Outcomes can differ between replicates (some available provider fails with 0 < rate < 1 or has jitter);
# the backend decides this from the scenario itself, and the preview confirms the unit counts.
STOCHASTIC = frozenset({"unreliable-v1", "repayment-failure-10-v1", "repayment-failure-30-v1",
                        "repayment-failure-50-v1", "repayment-timeouts-v1", "payment-timeouts-v1"})

STUDY_DIR = REPO_ROOT / "experiments" / "validation"
STUDY_FILE = "study.json"


@dataclass(frozen=True)
class Planned:
    """One configuration of the study: a short label for the reports and its run request entry."""

    label: str
    family: str
    request: dict


def _budget(**limits) -> dict:
    return {k: v for k, v in limits.items() if v is not None}


def configurations(thresholds: tuple[float, ...] = THRESHOLDS) -> list[Planned]:
    """The study's configurations in a fixed order (27 with the initial threshold grid)."""
    planned = [
        Planned("FULL_ACQUISITION", "FULL_ACQUISITION", {"policyId": "FULL_ACQUISITION"}),
        Planned("INITIAL_ONLY", "INITIAL_ONLY", {"policyId": "INITIAL_ONLY"}),
        Planned("REPAYMENT_FIRST", "STATIC_IMPORTANCE", {"policyId": "REPAYMENT_FIRST"}),
        Planned("STATIC_IMPORTANCE k=2", "STATIC_IMPORTANCE",
                {"policyId": "STATIC_IMPORTANCE", "budget": _budget(maxAttempts=2)}),
    ]
    for family in ("FIXED_ORDER", "COST_FIRST", "LATENCY_FIRST"):
        for k in (1, 2):
            planned.append(Planned(f"{family} k={k}", family, {"policyId": family, "budget": _budget(maxAttempts=k)}))
        if family == "COST_FIRST":
            planned.append(Planned("COST_FIRST cost<=2", family, {"policyId": family, "budget": _budget(maxCost=2)}))
        if family == "LATENCY_FIRST":
            planned.append(Planned("LATENCY_FIRST time<=400ms", family,
                                   {"policyId": family, "budget": _budget(maxSimulatedMs=400)}))
    for k in (1, 2):
        planned.append(Planned(f"RANDOM k={k}", "RANDOM", {"policyId": "RANDOM", "policyParameters": {
            "seed": RANDOM_SEED}, "budget": _budget(maxAttempts=k)}))
    for h in sorted(thresholds):
        planned.append(Planned(threshold_label(h), "SIMPLE_THRESHOLD", {
            "policyId": "SIMPLE_THRESHOLD", "policyParameters": {"entropyThresholdBits": h}}))
    for c in ADAPTIVE_COST_WEIGHTS:
        planned.append(Planned(adaptive_label(c), "ADAPTIVE", {"policyId": "ADAPTIVE", "policyParameters": {
            **SELECTED, "costWeightBitsPerUnit": c}}))
    planned.append(Planned(BUDGETED_ADAPTIVE, "ADAPTIVE", {"policyId": "ADAPTIVE", "policyParameters": dict(SELECTED),
                                                           "budget": _budget(maxAttempts=1)}))
    labels = [p.label for p in planned]
    if len(set(labels)) != len(labels):
        raise ValueError(f"duplicate configuration labels: {labels}")
    return planned


def threshold_label(h: float) -> str:
    return f"SIMPLE_THRESHOLD h={h:g}"


def adaptive_label(cost_weight: float) -> str:
    return f"ADAPTIVE c={cost_weight:g}"


SELECTED_ADAPTIVE = adaptive_label(SELECTED["costWeightBitsPerUnit"])
BUDGETED_ADAPTIVE = "ADAPTIVE selected k=1"


def label_of(policy: dict) -> str:
    """The study label of a configuration as a run stores it (family, parameters, budget)."""
    family, params = policy["family"], policy.get("parameters") or {}
    budget = {k: v for k, v in (policy.get("budget") or {}).items() if v is not None}
    attempts, cost, ms = budget.get("maxAttempts"), budget.get("maxCost"), budget.get("maxSimulatedMs")
    if family in ("FULL_ACQUISITION", "INITIAL_ONLY") and not budget:
        return family
    if family == "STATIC_IMPORTANCE" and budget == {"maxAttempts": 1}:
        return "REPAYMENT_FIRST"
    if family == "SIMPLE_THRESHOLD" and not budget:
        return threshold_label(float(params["entropyThresholdBits"]))
    if family == "ADAPTIVE":
        if int(params["sampleSize"]) != SELECTED["sampleSize"] \
                or float(params["latencyWeightBitsPerSecond"]) != SELECTED["latencyWeightBitsPerSecond"]:
            raise ValueError(f"not a study configuration: {policy.get('key')}")
        if not budget:
            return adaptive_label(float(params["costWeightBitsPerUnit"]))
        if budget == {"maxAttempts": 1} and float(params["costWeightBitsPerUnit"]) == SELECTED["costWeightBitsPerUnit"]:
            return BUDGETED_ADAPTIVE
    if family in ("STATIC_IMPORTANCE", "FIXED_ORDER", "COST_FIRST", "LATENCY_FIRST", "RANDOM"):
        if family == "RANDOM" and int(params.get("seed", -1)) != RANDOM_SEED:
            raise ValueError(f"not a study configuration: {policy.get('key')}")
        if set(budget) == {"maxAttempts"}:
            return f"{family} k={attempts}"
        if family == "COST_FIRST" and budget == {"maxCost": cost} and float(cost) == 2:
            return "COST_FIRST cost<=2"
        if family == "LATENCY_FIRST" and budget == {"maxSimulatedMs": ms} and int(ms) == 400:
            return "LATENCY_FIRST time<=400ms"
    raise ValueError(f"not a study configuration: {policy.get('key')}")


# --- Runs -------------------------------------------------------------------------------------

def scenario_units(planned: list[Planned], scenario: str, replicates: int, records: int = RECORDS) -> int:
    """Units of one scenario, by the runner's rule: every replicate for stochastic scenarios and RANDOM."""
    return sum(records * (replicates if scenario in STOCHASTIC or p.family == "RANDOM" else 1) for p in planned)


@dataclass(frozen=True)
class StudyRun:
    name: str
    group: str
    scenarios: tuple[str, ...]
    replicates: int
    units: int

    def request(self, planned: list[Planned]) -> dict:
        return {"name": self.name, "records": {"mode": "ALL"}, "replicates": self.replicates,
                "scenarioIds": list(self.scenarios), "policies": [p.request for p in planned]}


def study_runs(planned: list[Planned], raised: dict[str, int] | None = None, records: int = RECORDS) -> list[StudyRun]:
    """The runs of the study. A scenario with a raised replicate count is taken out of its group and
    run alone; every configuration of that scenario gets the new count."""
    raised = raised or {}
    unknown = set(raised) - STOCHASTIC
    if unknown:
        raise ValueError(f"only stochastic scenarios get more replicates: {sorted(unknown)}")
    runs = []
    for group, scenarios in RUN_GROUPS:
        kept = tuple(s for s in scenarios if s not in raised)
        if kept:
            units = sum(scenario_units(planned, s, REPLICATES, records) for s in kept)
            runs.append(StudyRun(f"WP-G {group} (validation)", group, kept, REPLICATES, units))
        for s in scenarios:
            if s in raised:
                r = raised[s]
                runs.append(StudyRun(f"WP-G {s} R={r} (validation)", group, (s,), r,
                                     scenario_units(planned, s, r, records)))
    too_large = [r.name for r in runs if r.units > MAX_UNITS_PER_RUN]
    if too_large:
        raise ValueError(f"runs above {MAX_UNITS_PER_RUN} units: {too_large}")
    covered = sorted(s for r in runs for s in r.scenarios)
    if covered != sorted(SCENARIOS):
        raise ValueError("the runs do not cover every scenario exactly once")
    return runs


# --- Cost-only coverage of the threshold grid -------------------------------------------------

def threshold_check_request(thresholds: tuple[float, ...]) -> dict:
    """A cost-only check run: the selected ADAPTIVE and the given thresholds in default-v1."""
    by_label = {p.label: p for p in configurations(thresholds)}
    policies = [by_label[SELECTED_ADAPTIVE].request] + [by_label[threshold_label(h)].request for h in sorted(thresholds)]
    return {"name": "WP-G threshold cost check (validation, cost only)", "records": {"mode": "ALL"},
            "replicates": 1, "scenarioIds": [PRIMARY], "policies": policies}


def costs_from_summary(run: dict, summary: dict, scenario: str = PRIMARY) -> dict[str, float]:
    """Mean cost per study label in one scenario, from the operational summary (no labels involved)."""
    labels = {p["index"]: label_of(p) for p in run["policies"]}
    scenario_index = {s["index"]: s["scenario"]["version"] for s in run["scenarios"]}
    return {labels[g["policyIndex"]]: float(g["summary"]["cost"]["mean"]) for g in summary["groups"]
            if scenario_index[g["scenarioIndex"]] == scenario}


def threshold_coverage(costs: dict[float, float], adaptive_cost: float) -> dict:
    """Decides, from mean costs in default-v1 only, whether the threshold grid is good enough.

    Covered: some h has |cost(h) − adaptive cost| ≤ 0.1. Otherwise one more h is proposed (and costed in
    another check run): between the two neighboring thresholds whose costs lie on both sides of the
    adaptive cost, the midpoint, unless they are closer than 0.0125; if every cost is above the adaptive
    cost, the next h above the grid in steps of 0.05 (a higher h stops sooner); if every cost is below, the
    next h below; never outside [0.05, 0.95]. When nothing more can be proposed, the closest h is used and
    the comparison is called the closest-cost comparison. Ties: the smaller absolute cost difference,
    then the smaller h.
    """
    if not costs:
        raise ValueError("no threshold costs")
    hs = sorted(costs)
    chosen = min(hs, key=lambda h: (abs(costs[h] - adaptive_cost), h))
    result = {"adaptiveCost": adaptive_cost, "costs": {f"{h:g}": costs[h] for h in hs}, "chosen": chosen,
              "costDifference": costs[chosen] - adaptive_cost, "tolerance": THRESHOLD_TOLERANCE}
    if abs(costs[chosen] - adaptive_cost) <= THRESHOLD_TOLERANCE:
        return {**result, "covered": True, "next": None, "exhausted": False}
    above = [h for h in hs if costs[h] > adaptive_cost]
    below = [h for h in hs if costs[h] < adaptive_cost]
    proposal = None
    for lo, hi in zip(hs, hs[1:]):
        if (costs[lo] - adaptive_cost) * (costs[hi] - adaptive_cost) < 0:
            if hi - lo >= 2 * THRESHOLD_MIN_GAP:
                proposal = round((lo + hi) / 2, 6)
            break
    else:
        if below and not above:
            candidate = round(hs[0] - THRESHOLD_STEP, 6)
        else:
            candidate = round(hs[-1] + THRESHOLD_STEP, 6)
        if THRESHOLD_BOUNDS[0] <= candidate <= THRESHOLD_BOUNDS[1] and candidate not in costs:
            proposal = candidate
    return {**result, "covered": False, "next": proposal, "exhausted": proposal is None}


# --- Replicate rule ---------------------------------------------------------------------------

RAISED_REPLICATES = 10
REPLICATE_METRICS = ("rocAuc", "logLoss")


def replicate_checks(run: dict, evaluation: dict) -> list[dict]:
    """The predeclared replicate rule (decision 005): for the selected ADAPTIVE and FULL_ACQUISITION in each
    stochastic scenario, ROC-AUC and log loss: the standard error of the mean over replicates
    (replicate SD / sqrt(R)) against a quarter of the bootstrap interval's half-width. If it is larger,
    the scenario is raised to R = 10 for every configuration."""
    labels = {p["index"]: label_of(p) for p in run["policies"]}
    rows = []
    for g in evaluation["groups"]:
        if labels[g["policyIndex"]] not in (SELECTED_ADAPTIVE, "FULL_ACQUISITION") or g["replicates"] < 2:
            continue
        for name in REPLICATE_METRICS:
            m = g["metrics"][name]
            se = m["replicateSd"] / g["replicates"] ** 0.5
            half = (m["high"] - m["low"]) / 2
            rows.append({"scenarioId": g["scenarioId"], "configuration": labels[g["policyIndex"]], "metric": name,
                         "replicates": g["replicates"], "replicateSd": m["replicateSd"], "standardError": se,
                         "halfWidth": half, "limit": half / 4, "triggered": se > half / 4})
    return sorted(rows, key=lambda r: (r["scenarioId"], r["configuration"], r["metric"]))


def raise_replicates(study: dict, scenario: str, replicates: int = RAISED_REPLICATES) -> dict:
    """Records that a scenario is rerun with more replicates: the earlier run stays in the study as
    superseded provenance for that scenario, and the scenario gets a run of its own."""
    if scenario not in STOCHASTIC:
        raise ValueError(f"{scenario} is not stochastic")
    raised = dict(study.get("raisedReplicates") or {})
    if raised.get(scenario) == replicates:
        raise ValueError(f"{scenario} already has R = {replicates}")
    raised[scenario] = replicates
    for r in study["runs"]:
        if scenario in r["scenarios"] and scenario not in r.get("supersededScenarios", []):
            r["supersededScenarios"] = sorted(set(r.get("supersededScenarios", [])) | {scenario})
    return {**study, "raisedReplicates": raised}


def current_runs(study: dict) -> dict[str, str]:
    """For every scenario, the run whose results are used (the latest that is not superseded for it)."""
    current: dict[str, str] = {}
    for r in study["runs"]:
        for s in r["scenarios"]:
            if s not in r.get("supersededScenarios", []):
                current[s] = r["runId"]
    return current


def run_provenance(run: dict) -> dict:
    """What identifies a run: ID, versions, configuration hash, configurations and scenarios."""
    return {"id": run["id"], "name": run["name"], "datasetSplit": run["datasetSplit"],
            "recordCount": run["recordCount"], "codeVersion": run["codeVersion"], "configHash": run["configHash"],
            "modelVersion": run["modelVersion"], "referenceVersion": run["referenceVersion"],
            "featureConfigVersion": run["featureConfigVersion"], "startedAt": run["startedAt"],
            "finishedAt": run["finishedAt"], "configurations": [p["key"] for p in run["policies"]],
            "scenarios": [s["scenario"]["version"] for s in run["scenarios"]]}


# --- Study file -------------------------------------------------------------------------------

def load_study(study_dir: Path = STUDY_DIR) -> dict:
    path = study_dir / STUDY_FILE
    if path.exists():
        return json.loads(path.read_text(encoding="utf-8"))
    return {"thresholds": list(THRESHOLDS), "thresholdChecks": [], "raisedReplicates": {}, "runs": []}


def save_study(study: dict, study_dir: Path = STUDY_DIR) -> Path:
    study_dir.mkdir(parents=True, exist_ok=True)
    path = study_dir / STUDY_FILE
    path.write_text(json.dumps(study, indent=2) + "\n", encoding="utf-8", newline="\n")
    return path


def describe(planned: list[Planned], runs: list[StudyRun]) -> str:
    lines = [f"{len(planned)} configurations, {len(SCENARIOS)} scenarios, {len(runs)} runs, "
             f"{sum(r.units for r in runs):,} units"]
    for r in runs:
        lines.append(f"  {r.name}: {', '.join(r.scenarios)}; R = {r.replicates}; {r.units:,} units")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--backend", default="http://localhost:8080")
    parser.add_argument("--study-dir", type=Path, default=STUDY_DIR)
    sub = parser.add_subparsers(dest="command", required=True)
    plan = sub.add_parser("plan")
    plan.add_argument("--preview", action="store_true", help="validate every run request in the backend")
    check = sub.add_parser("threshold-check")
    check.add_argument("--submit", action="store_true")
    check.add_argument("--confirm", action="store_true", help="really start the check run")
    result = sub.add_parser("threshold-result")
    result.add_argument("--run", action="append", required=True, help="completed check run(s)")
    submit = sub.add_parser("submit")
    submit.add_argument("--group", required=True)
    submit.add_argument("--confirm", action="store_true", help="really start the run")
    replicate = sub.add_parser("replicate-check")
    replicate.add_argument("--run", required=True, help="an evaluated study run")
    raise_cmd = sub.add_parser("raise-replicates")
    raise_cmd.add_argument("--scenario", required=True)
    args = parser.parse_args(argv)

    client = BackendClient(args.backend)
    study = load_study(args.study_dir)
    thresholds = tuple(study["thresholds"])
    planned = configurations(thresholds)
    runs = study_runs(planned, study.get("raisedReplicates"))

    if args.command == "plan":
        print(describe(planned, runs))
        if args.preview:
            for r in runs:
                preview = client.preview(r.request(planned))
                status = "matches" if preview["totalUnits"] == r.units else f"DIFFERS from {r.units:,}"
                print(f"  preview {r.name}: {preview['totalUnits']:,} units ({status}); hash {preview['configHash']}")
                if preview["totalUnits"] != r.units:
                    return 1
        return 0

    if args.command == "threshold-check":
        tested = {float(h) for c in study["thresholdChecks"] for h in c["costs"]}
        missing = tuple(h for h in thresholds if h not in tested)
        body = threshold_check_request(missing or thresholds)
        if not (args.submit and args.confirm):
            print(json.dumps(body, indent=2))
            print("Not started (needs --submit --confirm).")
            return 0
        run = client.create_run(body)
        print(f"Threshold check run {run['id']} {run['status']} ({run['totalUnits']} units)")
        return 0

    if args.command == "threshold-result":
        costs: dict[float, float] = {}
        adaptive = []
        provenance = []
        for run_id in args.run:
            run = client.run(run_id)
            if run["status"] != "COMPLETED" or run["datasetSplit"] != "validation":
                print(f"Run {run_id} is {run['status']} on {run['datasetSplit']}", file=sys.stderr)
                return 1
            per_label = costs_from_summary(run, client.summary(run_id))
            adaptive.append(per_label.pop(SELECTED_ADAPTIVE))
            costs.update({float(label.split("h=")[1]): c for label, c in per_label.items()})
            provenance.append(run_provenance(run))
        if max(adaptive) - min(adaptive) > 1e-9:
            print(f"The selected ADAPTIVE cost differs between check runs: {adaptive}", file=sys.stderr)
            return 1
        coverage = threshold_coverage(costs, adaptive[0])
        # Every step is kept: the costs seen so far and the decision taken from them.
        study["thresholdChecks"] = [*study["thresholdChecks"],
                                    {"step": len(study["thresholdChecks"]) + 1, "runs": provenance, **coverage}]
        if coverage["next"] is not None:
            study["thresholds"] = sorted(set(thresholds) | {coverage["next"]})
        study["matchedThreshold"] = coverage["chosen"] if coverage["next"] is None else None
        print(json.dumps(coverage, indent=2))
        print(f"Written to {save_study(study, args.study_dir)}")
        return 0

    if args.command == "replicate-check":
        evaluation = client.evaluation(args.run)
        if evaluation.get("status") != "OK":
            print(f"Run {args.run} has no usable evaluation: {evaluation.get('error')}", file=sys.stderr)
            return 1
        rows = replicate_checks(client.run(args.run), evaluation["evaluation"])
        for r in rows:
            print(f"  {r['scenarioId']} {r['configuration']} {r['metric']}: SE {r['standardError']:.5f} vs limit "
                  f"{r['limit']:.5f}{'  TRIGGERED' if r['triggered'] else ''}")
        study.setdefault("replicateChecks", {})[args.run] = rows
        print(f"Written to {save_study(study, args.study_dir)}")
        return 0

    if args.command == "raise-replicates":
        study = raise_replicates(study, args.scenario)
        print(describe(planned, study_runs(planned, study["raisedReplicates"])))
        print(f"Written to {save_study(study, args.study_dir)}")
        return 0

    selected = [r for r in runs if r.group == args.group or r.name == args.group]
    if len(selected) != 1:
        print(f"Unknown or ambiguous run {args.group}; runs: {[r.group for r in runs]}", file=sys.stderr)
        return 1
    run_plan = selected[0]
    if study.get("matchedThreshold") is None:
        print("The threshold grid is not settled yet (threshold-check / threshold-result first)", file=sys.stderr)
        return 1
    if any(r["name"] == run_plan.name and not r.get("superseded") for r in study["runs"]):
        print(f"{run_plan.name} has already been started", file=sys.stderr)
        return 1
    body = run_plan.request(planned)
    if not args.confirm:
        print(json.dumps(body, indent=2))
        print("Not started (needs --confirm).")
        return 0
    run = client.create_run(body)
    study["runs"].append({"name": run_plan.name, "group": run_plan.group, "scenarios": list(run_plan.scenarios),
                          "replicates": run_plan.replicates, "runId": run["id"], "totalUnits": run["totalUnits"],
                          "configHash": run["configHash"], "superseded": False})
    save_study(study, args.study_dir)
    print(f"{run_plan.name}: run {run['id']} {run['status']} ({run['totalUnits']} units)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
