"""Runs the validation study (decision 005) one run at a time, with checks before and after every run.

    python -m ml_service.analysis.study_runner status
    python -m ml_service.analysis.study_runner execute --confirm            # every remaining run in order
    python -m ml_service.analysis.study_runner execute --confirm --only original

Before a run: the repository has no uncommitted changes, the backend reports the current commit as its
code version, the threshold grid is settled, and the backend's preview of the request has the planned
number of units. After a run: it completed with every unit and no failed unit, its configurations,
scenarios, model, value reference, feature configuration and code version are the expected ones, the
automatic evaluation is complete, and the replicate rule is applied to its stochastic scenarios (a
triggered scenario gets its R = 10 run queued, which runs as part of the same execution). Every run is
recorded in the study file with its duration, throughput and the growth of the results table.

Execution stops at the first problem; nothing is skipped silently. Without ``--confirm`` nothing starts.
"""

from __future__ import annotations

import argparse
import subprocess
import sys
import time
import urllib.error
from datetime import datetime, timezone
from pathlib import Path
from typing import Callable

from ml_service.analysis.study_matrix import (
    STOCHASTIC,
    STUDY_DIR,
    StudyRun,
    configurations,
    label_of,
    load_study,
    raise_replicates,
    replicate_checks,
    run_provenance,
    save_study,
    study_runs,
)
from ml_service.evaluation.client import BackendClient
from ml_service.paths import REPO_ROOT

MODEL_VERSION = "mask-hgb-fg-2-d17dd85b"
REFERENCE_VERSION = "ref-fg-2-60c26635"
FEATURE_CONFIG_VERSION = "fg-2"
RECORDS = 4500
POLL_SECONDS = 30
EVALUATION_WAIT_SECONDS = 2 * 3600
POSTGRES_CONTAINER = "provider-aware-acquisition-postgres-1"


class StudyRunError(RuntimeError):
    """A check before or after a run failed; execution stops."""


def _git(*args: str) -> str:
    return subprocess.run(["git", *args], cwd=REPO_ROOT, capture_output=True, text=True, check=True).stdout.strip()


def repository_state() -> tuple[str, bool]:
    """The current commit (short) and whether every tracked file outside the study's own outputs
    (`experiments/validation/`, which the runner writes) is unchanged."""
    changed = _git("status", "--porcelain", "--untracked-files=no", "--", ".", ":(exclude)experiments/validation")
    return _git("rev-parse", "--short", "HEAD"), not changed


def result_table_bytes() -> int | None:
    """Size of the results table in PostgreSQL (best effort, for the growth record)."""
    try:
        out = subprocess.run(["docker", "exec", POSTGRES_CONTAINER, "psql", "-U", "acquisition", "-d", "acquisition",
                              "-At", "-c", "SELECT pg_total_relation_size('experiment_result')"],
                             capture_output=True, text=True, check=True, timeout=60).stdout.strip()
        return int(out)
    except (OSError, subprocess.SubprocessError, ValueError):
        return None


def preflight(client: BackendClient, study: dict, plan: StudyRun, planned: list, state: tuple[str, bool]) -> dict:
    """Checks before a run; returns the backend's preview of its request."""
    commit, clean = state
    if not clean:
        raise StudyRunError("the repository has uncommitted changes; the run could not be tied to a commit")
    if study.get("matchedThreshold") is None:
        raise StudyRunError("the threshold grid is not settled (threshold-check / threshold-result first)")
    preview = client.preview(plan.request(planned))
    if preview["codeVersion"] != commit:
        raise StudyRunError(f"the backend reports code version {preview['codeVersion']}, the repository is at {commit};"
                            " rebuild the stack with CODE_VERSION set to the current commit")
    if preview["totalUnits"] != plan.units:
        raise StudyRunError(f"{plan.name}: the preview has {preview['totalUnits']} units, the plan {plan.units}")
    return preview


def verify(run: dict, evaluation: dict | None, preview: dict, plan: StudyRun, planned: list) -> list[str]:
    """Problems of a finished run (empty if every check passes)."""
    problems = []
    expect = {"status": "COMPLETED", "datasetSplit": "validation", "recordCount": RECORDS, "failedUnits": 0,
              "totalUnits": plan.units, "doneUnits": plan.units, "codeVersion": preview["codeVersion"],
              "configHash": preview["configHash"], "modelVersion": MODEL_VERSION, "referenceVersion": REFERENCE_VERSION,
              "featureConfigVersion": FEATURE_CONFIG_VERSION}
    for field, value in expect.items():
        if run.get(field) != value:
            problems.append(f"{field} is {run.get(field)!r}, expected {value!r}")
    scenarios = [s["scenario"]["version"] for s in run.get("scenarios", [])]
    if scenarios != list(plan.scenarios):
        problems.append(f"scenarios are {scenarios}, expected {list(plan.scenarios)}")
    try:
        labels = [label_of(p) for p in run.get("policies", [])]
    except ValueError as e:
        labels = []
        problems.append(str(e))
    if labels != [p.label for p in planned]:
        problems.append("the run's configurations are not the study's 28 in order")
    if [p["key"] for p in run.get("policies", [])] != [p["key"] for p in preview["policies"]]:
        problems.append("the run's configuration keys differ from the preview")
    if evaluation is None:
        problems.append("no evaluation was stored")
    elif evaluation.get("status") != "OK":
        problems.append(f"evaluation failed: {evaluation.get('error')}")
    else:
        e = evaluation["evaluation"]
        groups = len(planned) * len(plan.scenarios)
        if not e.get("complete") or e.get("incompleteGroups"):
            problems.append(f"evaluation incomplete: {e.get('incompleteGroups')}")
        if len(e.get("groups", [])) != groups:
            problems.append(f"evaluation has {len(e.get('groups', []))} groups, expected {groups}")
        if e.get("units") != plan.units or e.get("records") != RECORDS or e.get("split") != "validation":
            problems.append("evaluation units, records or split differ from the run")
    return problems


def _evaluation_or_none(client: BackendClient, run_id: str) -> dict | None:
    try:
        return client.evaluation(run_id)
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


def _now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def execute(client: BackendClient, study_dir: Path, only: str | None = None,
            sleep: Callable[[float], None] = time.sleep, state: Callable[[], tuple[str, bool]] = repository_state,
            table_bytes: Callable[[], int | None] = result_table_bytes, log: Callable[[str], None] = print) -> int:
    """Runs every remaining run (or one group) in order; returns 0 if all passed, 1 at the first problem."""
    while True:
        study = load_study(study_dir)
        planned = configurations(tuple(study["thresholds"]))
        started = {r["name"] for r in study["runs"]}
        remaining = [r for r in study_runs(planned, study.get("raisedReplicates"))
                     if r.name not in started and (only is None or r.group == only)]
        if not remaining:
            log("No run left to start.")
            return 0
        plan = remaining[0]
        try:
            preview = preflight(client, study, plan, planned, state())
        except StudyRunError as e:
            log(f"STOPPED before {plan.name}: {e}")
            return 1
        before = table_bytes()
        run = client.create_run(plan.request(planned))
        entry = {"name": plan.name, "group": plan.group, "scenarios": list(plan.scenarios),
                 "replicates": plan.replicates, "runId": run["id"], "totalUnits": run["totalUnits"],
                 "configHash": run["configHash"], "codeVersion": preview["codeVersion"], "submittedAt": _now(),
                 "resultTableBytesBefore": before}
        study["runs"].append(entry)
        save_study(study, study_dir)
        log(f"{plan.name}: run {run['id']} started ({run['totalUnits']:,} units)")

        while run["status"] in ("QUEUED", "RUNNING"):
            sleep(POLL_SECONDS)
            run = client.run(run["id"])
        waited = 0
        evaluation = _evaluation_or_none(client, run["id"]) if run["status"] == "COMPLETED" else None
        while run["status"] == "COMPLETED" and evaluation is None and waited < EVALUATION_WAIT_SECONDS:
            sleep(POLL_SECONDS)
            waited += POLL_SECONDS
            evaluation = _evaluation_or_none(client, run["id"])

        problems = verify(run, evaluation, preview, plan, planned)
        start, finish = run.get("startedAt"), run.get("finishedAt")
        seconds = None
        if start and finish:
            seconds = (datetime.fromisoformat(finish.replace("Z", "+00:00"))
                       - datetime.fromisoformat(start.replace("Z", "+00:00"))).total_seconds()
        after = table_bytes()
        entry.update({"status": run["status"], "provenance": run_provenance(run) if run.get("policies") else None,
                      "durationSeconds": seconds,
                      "unitsPerSecond": run["totalUnits"] / seconds if seconds else None,
                      "resultTableBytesAfter": after,
                      "evaluatedAt": (evaluation or {}).get("evaluatedAt"),
                      "checks": problems or "passed"})
        study = load_study(study_dir)
        study["runs"] = [entry if r["runId"] == entry["runId"] else r for r in study["runs"]]
        if problems:
            save_study(study, study_dir)
            log(f"STOPPED after {plan.name}: " + "; ".join(problems))
            return 1

        triggered = []
        if plan.replicates == 5 and any(s in STOCHASTIC for s in plan.scenarios):
            rows = replicate_checks(run, evaluation["evaluation"])
            study.setdefault("replicateChecks", {})[run["id"]] = rows
            triggered = sorted({r["scenarioId"] for r in rows if r["triggered"]})
        for scenario in triggered:
            study = raise_replicates(study, scenario)
        save_study(study, study_dir)
        rate = f"{entry['unitsPerSecond']:.0f} units/s" if entry["unitsPerSecond"] else "unknown rate"
        log(f"{plan.name}: passed; {seconds or 0:.0f} s, {rate}"
            + (f"; R = 10 queued for {', '.join(triggered)}" if triggered else ""))


def status(study: dict) -> str:
    planned = configurations(tuple(study["thresholds"]))
    started = {r["name"]: r for r in study["runs"]}
    lines = []
    for r in study_runs(planned, study.get("raisedReplicates")):
        s = started.get(r.name)
        state = "not started" if s is None else f"{s.get('status', 'submitted')}, checks {s.get('checks', '-')}"
        lines.append(f"  {r.name}: {r.units:,} units; {state}")
    superseded = [f"{r['name']} for {r['supersededScenarios']}" for r in study["runs"] if r.get("supersededScenarios")]
    if superseded:
        lines.append(f"  superseded: {superseded}")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--backend", default="http://localhost:8080")
    parser.add_argument("--study-dir", type=Path, default=STUDY_DIR)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("status")
    run = sub.add_parser("execute")
    run.add_argument("--confirm", action="store_true", help="really start runs")
    run.add_argument("--only", help="only the runs of this group")
    args = parser.parse_args(argv)
    if args.command == "status":
        print(status(load_study(args.study_dir)))
        return 0
    if not args.confirm:
        print(status(load_study(args.study_dir)))
        print("Not started (needs --confirm).")
        return 0
    return execute(BackendClient(args.backend), args.study_dir, args.only)


if __name__ == "__main__":
    sys.exit(main())
