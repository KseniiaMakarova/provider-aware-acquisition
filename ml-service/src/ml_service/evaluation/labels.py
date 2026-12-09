"""Label files of the evaluation: one file per split with the columns ID and label, validation only."""

from __future__ import annotations

import hashlib
from pathlib import Path

import pandas as pd

from ml_service.data.prepare import LABEL_COLUMN
from ml_service.evaluation.evaluate import EvaluationError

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
