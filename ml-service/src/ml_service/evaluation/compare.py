"""Paired comparisons between any two configurations of one run, and practical equivalence.

The evaluator compares every configuration with full acquisition; the parameter selection of WP-F
also compares configurations with each other (different K, cost or time weights). This module does
that with the same rules as the evaluator (``evaluate.py``):

* one set of bootstrap record weights for every configuration, scenario and replicate of the run,
  so differences are paired by record and by simulated outcome;
* metrics within each replicate, averaged over replicates; a configuration with one replicate is
  compared with every replicate of the other;
* 95% percentile intervals;
* the same completeness checks: only completed runs whose every unit succeeded, and only the
  validation split (parameter selection never uses the test split).

*Practically equal* (decision 004): the 95% interval of the paired difference lies entirely
within plus or minus the margin. A relative margin uses the reference configuration's value as the
denominator; if that value is 0, only the absolute margin applies. Failing to show equality is not
evidence that one configuration is better.
"""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np

from ml_service.evaluation.evaluate import (
    DEFAULT_SAMPLES,
    DEFAULT_SEED,
    EvaluationError,
    Group,
    _groups,
    _interval,
    _metric_values,
    _paired,
    check_complete,
)
from ml_service.evaluation.metrics import bootstrap_weights


@dataclass(frozen=True)
class Margin:
    """Practical-equivalence margin: absolute, and optionally relative to the reference value."""

    absolute: float
    relative: float = 0.0

    def width(self, reference_value: float) -> float:
        if self.relative and reference_value != 0:
            return max(self.absolute, self.relative * abs(reference_value))
        return self.absolute


# Research conventions of decision 004 (not properties of the providers).
MARGINS = {
    "cost": Margin(0.05, 0.05),
    "simulatedMs": Margin(20.0, 0.05),
    "rocAuc": Margin(0.005),
    "logLoss": Margin(0.005),
}


@dataclass(frozen=True)
class Difference:
    """Paired difference a − b of one metric, with its 95% interval."""

    difference: float
    low: float
    high: float

    def within(self, width: float) -> bool:
        return -width <= self.low and self.high <= width


class RunComparison:
    """All configurations of one evaluated run, ready for paired comparisons."""

    def __init__(self, run: dict, results: list[dict], labels: dict[str, int], samples: int = DEFAULT_SAMPLES,
                 seed: int = DEFAULT_SEED):
        if run["datasetSplit"] != "validation":
            raise EvaluationError(f"Run {run['id']} is on the {run['datasetSplit']} split; only validation runs"
                                  " are compared")
        self.run = run
        self.records = check_complete(run, results, labels)
        self.y = np.array([labels[r] for r in self.records], dtype="float64")
        self.groups, incomplete = _groups(run, results, self.records)
        if incomplete:
            raise EvaluationError(f"Run {run['id']} has groups with failed units: {incomplete[:3]}")
        self.weights = bootstrap_weights(len(self.records), samples, seed)
        self.ones = np.ones((1, len(self.records)))
        self._point: dict = {}
        self._boot: dict = {}
        self._paths = {(r["policyIndex"], r["scenarioIndex"], r["recordId"], r["replicate"]):
                       (tuple((s["providerId"], s["outcome"]) for s in r["steps"] or []), r["stopReason"])
                       for r in results}
        self.scenario_index = {s["scenario"]["version"]: s["index"] for s in run["scenarios"]}
        self.policy_key = {p["index"]: p["key"] for p in run["policies"]}

    def group(self, policy: int, scenario: int) -> Group:
        key = (policy, scenario)
        if key not in self.groups:
            raise EvaluationError(f"Policy {policy} in scenario {scenario} is incomplete or missing")
        return self.groups[key]

    def values(self, policy: int, scenario: int, boot: bool) -> dict[str, np.ndarray]:
        cache = self._boot if boot else self._point
        key = (policy, scenario)
        if key not in cache:
            cache[key] = _metric_values(self.group(policy, scenario), self.y, self.weights if boot else self.ones)
        return cache[key]

    def metric(self, policy: int, scenarios: list[int], name: str) -> float:
        """Point estimate of a metric, averaged over the given scenarios (one scenario: its value)."""
        return float(np.mean([self.values(policy, s, False)[name].mean() for s in scenarios]))

    def difference(self, a: int, b: int, scenarios: list[int], name: str) -> Difference:
        """Paired difference a − b of a metric averaged over the given scenarios, with its 95% interval."""
        point = np.mean([_paired(self.values(a, s, False)[name], self.values(b, s, False)[name])[0]
                         for s in scenarios])
        samples = np.mean([_paired(self.values(a, s, True)[name], self.values(b, s, True)[name])
                           for s in scenarios], axis=0)
        low, high = _interval(samples)
        return Difference(float(point), low, high)

    def practically_equal(self, a: int, reference: int, scenarios: list[int], name: str) -> bool:
        width = MARGINS[name].width(self.metric(reference, scenarios, name))
        return self.difference(a, reference, scenarios, name).within(width)

    def path(self, policy: int, scenario: int, record: str, replicate: int) -> tuple:
        """The unit's acquisition path ((provider, outcome), ...) and its stop reason."""
        return self._paths[(policy, scenario, record, replicate)]

    def decision_agreement(self, a: int, b: int, scenario: int) -> float:
        """Share of units whose whole acquisition path (providers, outcomes, stop reason) is identical."""
        ga, gb = self.group(a, scenario), self.group(b, scenario)
        replicates = max(ga.replicates, gb.replicates)
        same = total = 0
        for record in self.records:
            for k in range(1, replicates + 1):
                pa = self._paths[(a, scenario, record, 1 if ga.replicates == 1 else k)]
                pb = self._paths[(b, scenario, record, 1 if gb.replicates == 1 else k)]
                same += pa == pb
                total += 1
        return same / total

    def meets_quality_criterion(self, policy: int, reference: int, scenario: int) -> tuple[bool, dict]:
        """Section 6.6: ROC-AUC difference lower bound above −0.01, log-loss upper bound below +0.01 nats."""
        auc = self.difference(policy, reference, [scenario], "rocAuc")
        loss = self.difference(policy, reference, [scenario], "logLoss")
        return auc.low > -0.01 and loss.high < 0.01, {"rocAuc": auc.__dict__, "logLoss": loss.__dict__}
