"""Binary quality metrics with record weights, vectorized over bootstrap samples.

Every function takes labels ``y`` (0/1, positive class = default), probabilities ``p`` and a weight
matrix ``w`` of shape (B, n): row b holds how often each record is drawn in bootstrap sample b (all
ones gives the plain metric). They return one value per row and agree with scikit-learn's
``roc_auc_score``, ``average_precision_score``, ``log_loss`` and ``brier_score_loss`` with
``sample_weight`` (tests compare them).
"""

from __future__ import annotations

import numpy as np

EPS = 1e-15


def _groups(p: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Order of the records by probability, and the start of each group of equal probabilities."""
    order = np.argsort(p, kind="stable")
    sorted_p = p[order]
    starts = np.flatnonzero(np.r_[True, sorted_p[1:] != sorted_p[:-1]])
    return order, starts


def roc_auc(y: np.ndarray, p: np.ndarray, w: np.ndarray) -> np.ndarray:
    """Area under the ROC curve; ties count one half."""
    order, starts = _groups(p)
    wy = w[:, order] * y[order]
    wn = w[:, order] * (1 - y[order])
    pos = np.add.reduceat(wy, starts, axis=1)  # positive weight per group of equal probability
    neg = np.add.reduceat(wn, starts, axis=1)
    neg_below = np.cumsum(neg, axis=1) - neg
    total = pos.sum(axis=1) * neg.sum(axis=1)
    with np.errstate(invalid="ignore", divide="ignore"):
        return np.where(total > 0, (pos * (neg_below + 0.5 * neg)).sum(axis=1) / total, np.nan)


def average_precision(y: np.ndarray, p: np.ndarray, w: np.ndarray) -> np.ndarray:
    """Average precision (the PR-AUC of the report): sum over thresholds of recall gain times precision."""
    order, starts = _groups(-p)  # thresholds from the highest probability down
    wy = w[:, order] * y[order]
    wa = w[:, order]
    pos = np.add.reduceat(wy, starts, axis=1)
    alls = np.add.reduceat(wa, starts, axis=1)
    tp = np.cumsum(pos, axis=1)
    predicted = np.cumsum(alls, axis=1)
    total_pos = tp[:, -1:]
    with np.errstate(invalid="ignore", divide="ignore"):
        precision = np.where(predicted > 0, tp / predicted, 0.0)
        return np.where(total_pos[:, 0] > 0, (pos / total_pos * precision).sum(axis=1), np.nan)


def log_loss(y: np.ndarray, p: np.ndarray, w: np.ndarray) -> np.ndarray:
    """Mean negative log-likelihood with natural logarithms (nats)."""
    q = np.clip(p, EPS, 1 - EPS)
    loss = -(y * np.log(q) + (1 - y) * np.log(1 - q))
    return (w @ loss) / w.sum(axis=1)


def brier(y: np.ndarray, p: np.ndarray, w: np.ndarray) -> np.ndarray:
    """Mean squared difference between probability and outcome."""
    return (w @ (p - y) ** 2) / w.sum(axis=1)


def mean(values: np.ndarray, w: np.ndarray) -> np.ndarray:
    """Weighted mean of a per-record value (cost, time, calls)."""
    return (w @ values) / w.sum(axis=1)


QUALITY = {"rocAuc": roc_auc, "prAuc": average_precision, "logLoss": log_loss, "brier": brier}


def bootstrap_weights(n: int, samples: int, seed: int) -> np.ndarray:
    """Record weights of ``samples`` bootstrap samples: how often each record is drawn (multinomial)."""
    rng = np.random.default_rng(seed)
    return rng.multinomial(n, np.full(n, 1.0 / n), size=samples).astype("float64")
