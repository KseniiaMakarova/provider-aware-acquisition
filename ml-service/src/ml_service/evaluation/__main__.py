"""Evaluate experiment runs with held-out labels.

    python -m ml_service.evaluation evaluate --run <id> [--backend URL] [--labels-dir DIR] [--out DIR]
    python -m ml_service.evaluation watch [--backend URL] [--labels-dir DIR] [--interval SECONDS]

``evaluate`` evaluates one completed run, writes the evaluation to ``--out`` (default
``experiments/<run id>/evaluation.json``) and stores it in the backend. ``watch`` does this for every
completed validation run without an evaluation, again and again (the evaluator service of Docker
Compose). Only the label file of the run's split is read (``<labels-dir>/<split>.csv``: ID and label).

Test runs are refused: the held-out test evaluation needs the freeze manifest (planned).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
import time
from pathlib import Path

import pandas as pd

from ml_service.data.prepare import LABEL_COLUMN, LABELS_DIR
from ml_service.evaluation.client import BackendClient
from ml_service.evaluation.evaluate import DEFAULT_SAMPLES, DEFAULT_SEED, EvaluationError, evaluate
from ml_service.paths import REPO_ROOT
from ml_service.paths import data_dir as default_data_dir

ALLOWED_SPLITS = ("validation",)


def load_labels(labels_dir: Path, split: str) -> tuple[dict[str, int], str]:
    """Labels of one split and the SHA-256 of the file."""
    if split not in ALLOWED_SPLITS:
        raise EvaluationError(f"Runs on the {split} split cannot be evaluated here; the held-out test evaluation"
                              " needs the freeze manifest")
    path = labels_dir / f"{split}.csv"
    if not path.exists():
        raise EvaluationError(f"No label file {path}; run python -m ml_service.data.prepare")
    frame = pd.read_csv(path, dtype={"ID": str})
    if list(frame.columns) != ["ID", LABEL_COLUMN]:
        raise EvaluationError(f"{path} must have exactly the columns ID,{LABEL_COLUMN}")
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    return dict(zip(frame["ID"], frame[LABEL_COLUMN].astype(int), strict=True)), digest


def evaluate_run(client: BackendClient, run_id: str, labels_dir: Path, out_dir: Path | None, samples: int,
                 seed: int) -> dict:
    run = client.run(run_id)
    labels, digest = load_labels(labels_dir, run["datasetSplit"])
    started = time.perf_counter()
    payload = evaluate(run, client.results(run_id), labels, digest, samples, seed)
    payload["seconds"] = round(time.perf_counter() - started, 1)
    if out_dir is not None:
        out_dir.mkdir(parents=True, exist_ok=True)
        (out_dir / "evaluation.json").write_text(json.dumps(payload, indent=2), encoding="utf-8")
    client.store_evaluation(run_id, payload)
    return payload


def summary_lines(payload: dict) -> list[str]:
    lines = [f"Evaluation of {payload['experimentId']} ({payload['split']}, {payload['records']} records,"
             f" prevalence {payload['prevalence']:.3f}, {payload['bootstrap']['samples']} bootstrap samples)"]
    for g in payload["groups"]:
        m = g["metrics"]
        lines.append(f"  {g['scenarioId']:<26} {g['policyKey'][:60]:<60} ROC-AUC {m['rocAuc']['value']:.4f}"
                     f" [{m['rocAuc']['low']:.4f}, {m['rocAuc']['high']:.4f}]  cost {m['cost']['value']:.2f}")
    for e in payload["equivalentBehavior"]:
        lines.append(f"  identical behavior in {e['scenarioId']}: policies {e['policyIndices']}")
    return lines


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("evaluate", "watch"):
        p = sub.add_parser(name)
        p.add_argument("--backend", default="http://localhost:8080")
        p.add_argument("--labels-dir", type=Path, default=default_data_dir() / LABELS_DIR)
        p.add_argument("--samples", type=int, default=DEFAULT_SAMPLES)
        p.add_argument("--seed", type=int, default=DEFAULT_SEED)
    sub.choices["evaluate"].add_argument("--run", required=True)
    sub.choices["evaluate"].add_argument("--out", type=Path, default=None)
    sub.choices["watch"].add_argument("--interval", type=float, default=30)
    args = parser.parse_args(argv)
    client = BackendClient(args.backend)

    if args.command == "evaluate":
        out = args.out or REPO_ROOT / "experiments" / args.run
        try:
            payload = evaluate_run(client, args.run, args.labels_dir, out, args.samples, args.seed)
        except EvaluationError as e:
            print(f"Cannot evaluate: {e}", file=sys.stderr)
            return 1
        print("\n".join(summary_lines(payload)))
        print(f"Written to {out / 'evaluation.json'} and stored in the backend")
        return 0

    print(f"Watching {args.backend} for completed validation runs every {args.interval:.0f} s", flush=True)
    while True:
        try:
            for run_id in client.runs_to_evaluate(ALLOWED_SPLITS):
                print(f"Evaluating {run_id}", flush=True)
                try:
                    payload = evaluate_run(client, run_id, args.labels_dir, None, args.samples, args.seed)
                    print(f"Stored the evaluation of {run_id} ({payload['seconds']} s)", flush=True)
                except EvaluationError as e:
                    print(f"Cannot evaluate {run_id}: {e}", flush=True)
                    client.mark_unevaluable(run_id, str(e))
        except OSError as e:
            print(f"Backend not reachable: {e}", flush=True)
        time.sleep(args.interval)


if __name__ == "__main__":
    sys.exit(main())
