"""End-to-end smoke test of the running platform through its public API.

Runs complete acquisition sessions with every policy and several provider scenarios and checks
the main safeguards on the way: only the initial features are visible at the start, each
provider reveals exactly its own group, unacquired features, labels and demographics never
appear in any response, failed and timed-out calls reveal nothing and cost nothing, every
decision is explained, a finished session cannot be advanced, and records outside the served
split are refused. The comparison strategies and budgets behave as described. The scenario
catalog keeps the original presets unchanged, refuses invalid scenarios and the deletion of
presets, and keeps the sessions of a deleted custom scenario. A small batch experiment gives the same
results as interactive sessions, and its results and exports contain no feature values or labels;
with --compose, the evaluator container stores its label-based metrics.

The MVP checks find suitable validation records themselves (an adaptive session that stops
early, one that stops without any provider, one whose choice changes when Repayment History is
expensive, a timeout and a failure), so they do not depend on fixed record IDs.

Uses only the Python standard library. Typical use from the repository root:

    python scripts/smoke_test.py --compose        # test a throwaway copy of the application, then delete it
    python scripts/smoke_test.py --backend-url http://localhost:18080   # a test copy already started
                                                                        # with scripts/test_stack.py up

The test creates sessions, scenarios and an experiment run, so it needs an explicit target and never
falls back to the development stack: without --compose or --backend-url it refuses to run, and it
refuses the development stack (local ports 8080 and 4200) unless --allow-development-stack is given.

The --compose mode uses the separate test copy of scripts/test_stack.py (its own Compose project,
empty database, ports and image tags), so the development stack and its data are never touched. It needs the
generated files first: data/features/validation.csv
(python -m ml_service.data.prepare) and ml-service/artifacts (python -m ml_service.training.train and
python -m ml_service.training.reference).
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

import test_stack

REPO_ROOT = Path(__file__).resolve().parents[1]
# The development stack (compose.yaml defaults): its data must never receive test sessions by accident.
DEVELOPMENT_PORTS = {8080, 4200}
LOCAL_HOSTS = {"localhost", "127.0.0.1", "::1", "0.0.0.0", "host.docker.internal"}
FEATURE_CONFIG = REPO_ROOT / "config" / "feature-groups.json"
# The original Phase 3 scenario files; the catalog presets must keep their values.
ARCHIVED_SCENARIOS = REPO_ROOT / "config" / "archive" / "scenarios-v1"
SPLIT_MANIFEST = REPO_ROOT / "data" / "split-manifest.csv"


class SmokeTestFailure(Exception):
    pass


class Results:
    def __init__(self) -> None:
        self.passed = 0

    def check(self, condition: bool, description: str, detail: str = "") -> None:
        if not condition:
            raise SmokeTestFailure(f"{description}{': ' + detail if detail else ''}")
        self.passed += 1
        print(f"  PASS  {description}")

    @staticmethod
    def note(description: str) -> None:
        """Information that is not a check of its own (not counted)."""
        print(f"  INFO  {description}")


def request(method: str, url: str, body: dict | None = None) -> tuple[int, dict | str]:
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=10) as response:
            status, text = response.status, response.read().decode()
    except urllib.error.HTTPError as error:
        status, text = error.code, error.read().decode()
    try:
        return status, json.loads(text)
    except json.JSONDecodeError:
        return status, text


def error_code(body: dict | str) -> str | None:
    """The backend's error code, or None if the body is not the backend's JSON error (e.g. a proxy page)."""
    return body.get("error") if isinstance(body, dict) else None


def wait_until_up(url: str, timeout_s: float) -> None:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        try:
            if request("GET", url)[0] == 200:
                return
        except (urllib.error.URLError, ConnectionError, TimeoutError):
            pass
        time.sleep(1)
    raise SmokeTestFailure(f"{url} did not respond within {timeout_s:.0f} s")


def first_record_of(split: str) -> str:
    return records_of(split, 1)[0]


def records_of(split: str, count: int) -> list[str]:
    with SPLIT_MANIFEST.open(newline="") as f:
        return [row["ID"] for row in csv.DictReader(f) if row["split"] == split][:count]



def hidden_names(config: dict, acquired: list[str]) -> list[str]:
    """Feature names that must not appear while only the given providers are acquired."""
    unacquired = [f for p in config["providers"] if p["id"] not in acquired for f in p["features"]]
    return unacquired + config["excludedColumns"] + [config["dataset"]["targetColumn"]]


def leaked(config: dict, body: dict, acquired: list[str]) -> list[str]:
    text = json.dumps(body)
    return [name for name in hidden_names(config, acquired) if f'"{name}"' in text]


def run_session(api: str, config: dict, results: Results) -> None:
    initial = config["initialFeatures"]
    groups = {p["id"]: p["features"] for p in config["providers"]}

    def assert_nothing_hidden(body: dict, acquired: list[str], where: str) -> None:
        names = leaked(config, body, acquired)
        results.check(not names, f"{where}: no unacquired feature, label or demographic in the response", str(names))

    status, providers = request("GET", f"{api}/api/v1/providers")
    results.check(status == 200, "GET /providers returns 200", str(status))
    results.check([p["id"] for p in providers["providers"]] == list(groups),
                  "providers match config/feature-groups.json")

    record = first_record_of("validation")
    status, session = request("POST", f"{api}/api/v1/sessions", {"recordId": record, "policyId": "FIXED_ORDER"})
    results.check(status == 201, f"POST /sessions for validation record {record} returns 201", f"{status} {session}")
    session_id = session["sessionId"]
    results.check(session["observedMask"] == initial, "new session observes exactly the initial features")
    results.check(session["latestPrediction"]["sequenceNumber"] == 0, "initial prediction has sequence number 0")
    assert_nothing_hidden(session, [], "new session")
    print(f"        initial probability {session['latestPrediction']['probability']:.4f} "
          f"(model {session['modelVersion']})")

    acquired: list[str] = []
    for _ in range(len(groups) + 1):
        status, result = request("POST", f"{api}/api/v1/sessions/{session_id}/advance")
        results.check(status == 200, "POST /advance returns 200", f"{status} {result}")
        outcome = result["outcome"]
        state = result["session"]
        if outcome == "STOPPED":
            results.check(state["status"] == "COMPLETED", f"session completed ({state['stopReason']})")
            break
        step = result["step"]
        provider = step["providerId"]
        if outcome == "ACQUIRED":
            acquired.append(provider)
            results.check(list(step["acquiredFeatures"]) == groups[provider],
                          f"{provider} revealed exactly its own features")
        else:
            results.check(step["acquiredFeatures"] is None, f"failed {provider} revealed nothing")
        probability = state["latestPrediction"]["probability"]
        results.check(0.0 <= probability <= 1.0, "prediction is a probability")
        assert_nothing_hidden(result, acquired, f"after {provider}")
        print(f"        {outcome:<15} {provider:<18} probability {probability:.4f}  "
              f"cost {state['totalCost']}  simulated {state['accumulatedSimulatedMs']} ms")
    else:
        raise SmokeTestFailure("session did not stop after every provider was tried")

    status, error = request("POST", f"{api}/api/v1/sessions/{session_id}/advance")
    results.check(status == 409 and error_code(error) == "SESSION_NOT_ACTIVE",
                  "finished session cannot be advanced (409)", f"{status} {error}")

    status, history = request("GET", f"{api}/api/v1/sessions/{session_id}")
    results.check(status == 200 and len(history["predictions"]) == len(acquired) + 1,
                  "GET /sessions/{id} returns one prediction per successful acquisition plus the initial one")

    status, error = request("POST", f"{api}/api/v1/sessions",
                            {"recordId": first_record_of("train"), "policyId": "FIXED_ORDER"})
    results.check(status == 404 and error_code(error) == "RECORD_NOT_AVAILABLE",
                  "training-split record is refused (404)", f"{status} {error}")

    status, error = request("POST", f"{api}/api/v1/sessions",
                            {"recordId": record, "policyId": "FIXED_ORDER", "label": 1})
    results.check(status == 400, "request with an unknown field such as a label is refused (400)", str(status))


class Sessions:
    """Runs complete sessions and checks every response of each for leaks."""

    def __init__(self, api: str, config: dict) -> None:
        self.api = api
        self.config = config
        self.count = 0

    def play(self, record: str, policy: str, scenario: str | None = None, budget: dict | None = None,
             parameters: dict | None = None) -> dict:
        """Creates a session, advances it until it stops and returns its final state."""
        body = {"recordId": record, "policyId": policy, **({"scenarioId": scenario} if scenario else {}),
                **({"budget": budget} if budget else {}), **({"policyParameters": parameters} if parameters else {})}
        status, session = request("POST", f"{self.api}/api/v1/sessions", body)
        if status != 201:
            raise SmokeTestFailure(f"POST /sessions {body} returned {status} {session}")
        self._scan(session, [], f"new {policy} session for record {record}")
        for _ in range(len(self.config["providers"]) + 2):
            status, result = request("POST", f"{self.api}/api/v1/sessions/{session['sessionId']}/advance")
            if status != 200:
                raise SmokeTestFailure(f"POST /advance returned {status} {result}")
            self._scan(result, result["session"]["acquiredProviders"], f"{policy} record {record} {result['outcome']}")
            if result["outcome"] == "STOPPED":
                break
        else:
            raise SmokeTestFailure(f"{policy} session for record {record} did not stop")
        status, final = request("GET", f"{self.api}/api/v1/sessions/{session['sessionId']}")
        self._scan(final, final["acquiredProviders"], f"{policy} record {record} history")
        self.count += 1
        return final

    def _scan(self, body: dict, acquired: list[str], where: str) -> None:
        names = leaked(self.config, body, acquired)
        if names:
            raise SmokeTestFailure(f"{where}: response contains {names}")


def first_acquisition(session: dict) -> str | None:
    return session["steps"][0]["providerId"] if session["steps"] else None


def candidate(decision: dict, provider: str) -> dict:
    return next(c for c in decision["candidates"] if c["providerId"] == provider)


def run_mvp_checks(api: str, config: dict, results: Results) -> None:
    provider_ids = [p["id"] for p in config["providers"]]
    repayment = provider_ids[0]
    sessions = Sessions(api, config)
    records = records_of("validation", 60)

    status, policies = request("GET", f"{api}/api/v1/policies")
    results.check(status == 200 and {"ADAPTIVE", "FIXED_ORDER", "FULL_ACQUISITION"}
                  <= {p["id"] for p in policies["policies"]},
                  "GET /policies lists ADAPTIVE, FIXED_ORDER and FULL_ACQUISITION")
    status, scenarios = request("GET", f"{api}/api/v1/scenarios")
    scenario_ids = [s["id"] for s in scenarios["scenarios"]]
    results.check(status == 200 and scenarios["defaultScenario"] == "default-v1" and {
        "default-v1", "costly-repayment-v1", "repayment-unavailable-v1", "unreliable-v1"} <= set(scenario_ids),
                  "GET /scenarios lists the four demonstration scenarios, default-v1 by default")

    # 1 and 2: adaptive sessions that stop early, and one that stops before any provider.
    early, nothing = None, None
    for record in records:
        session = sessions.play(record, "ADAPTIVE")
        if session["stopReason"] != "INSUFFICIENT_EXPECTED_BENEFIT":
            continue
        if session["steps"] and early is None and len(session["acquiredProviders"]) < len(provider_ids):
            early = session
        if not session["steps"] and nothing is None:
            nothing = session
        if early and nothing:
            break
    results.check(early is not None, "an adaptive session acquires information and stops early")
    steps = early["steps"]
    results.check(all(s["decisionDetails"]["policyId"] == "ADAPTIVE"
                      and s["decisionDetails"]["estimation"]["method"] == "knn-eig-v1"
                      and candidate(s["decisionDetails"], s["providerId"])["score"] > 0 for s in steps),
                  "every adaptive acquisition is stored with its estimate and a positive score")
    stop = early["stopDecision"]
    results.check(stop["action"] == "STOP" and early["stopExplanation"]
                  and all(c["score"] <= 0 for c in stop["candidates"] if c["score"] is not None),
                  "the stop decision is stored with its explanation and no positive score")
    print(f"        record {early['recordId']}: {' + '.join(s['providerId'] for s in steps)}, then stop "
          f"(probability {early['predictions'][0]['probability']:.4f} -> {early['latestPrediction']['probability']:.4f}, "
          f"cost {early['totalCost']})")
    results.check(nothing is not None and nothing["totalCost"] == 0 and len(nothing["predictions"]) == 1,
                  "an adaptive session can stop without acquiring any provider")
    print(f"        record {nothing['recordId']}: stopped at the initial state")

    # 3: an expensive provider changes the decision for the same record.
    changed = None
    for record in records:
        neutral = sessions.play(record, "ADAPTIVE")
        if first_acquisition(neutral) != repayment:
            continue
        costly = sessions.play(record, "ADAPTIVE", "costly-repayment-v1")
        if first_acquisition(costly) != repayment:
            changed = (record, neutral, costly)
            break
    results.check(changed is not None, "an expensive Repayment History changes the adaptive decision for a record")
    record, neutral, costly = changed
    first_costly = costly["steps"][0]["decisionDetails"] if costly["steps"] else costly["stopDecision"]
    results.check(candidate(first_costly, repayment)["score"] < candidate(neutral["steps"][0]["decisionDetails"],
                                                                         repayment)["score"],
                  "its score is lower when it is expensive")
    print(f"        record {record}: default-v1 starts with {repayment}, costly-repayment-v1 "
          f"{'starts with ' + first_acquisition(costly) if costly['steps'] else 'stops at once'}")

    # 4: Repayment History unavailable.
    adaptive = sessions.play(records[0], "ADAPTIVE", "repayment-unavailable-v1")
    full = sessions.play(records[0], "FULL_ACQUISITION", "repayment-unavailable-v1")
    decisions = [s["decisionDetails"] for s in adaptive["steps"]] + [adaptive["stopDecision"]]
    results.check(all(s["providerId"] != repayment for s in adaptive["steps"] + full["steps"])
                  and all(candidate(d, repayment)["status"] == "UNAVAILABLE"
                          and candidate(d, repayment)["score"] is None for d in decisions),
                  "an unavailable provider is never estimated, chosen or called")
    results.check(full["stopReason"] == "NO_FEASIBLE_PROVIDERS"
                  and [s["providerId"] for s in full["steps"]] == provider_ids[1:],
                  "full acquisition without Repayment History stops with NO_FEASIBLE_PROVIDERS")

    # 5: simulated failures and timeouts.
    timeouts = {p["id"]: p["timeoutMs"] for s in scenarios["scenarios"] if s["id"] == "unreliable-v1"
                for p in s["providers"]}
    seen = set()
    for record in records:
        session = sessions.play(record, "FULL_ACQUISITION", "unreliable-v1")
        successes = [s for s in session["steps"] if s["status"] == "SUCCESS"]
        attempted = [s["providerId"] for s in session["steps"]]
        if len(attempted) != len(set(attempted)):
            raise SmokeTestFailure(f"a provider was called more than once: {session['sessionId']} {attempted}")
        for step in session["steps"]:
            if step["status"] == "SUCCESS":
                continue
            seen.add(step["failureType"])
            if step["acquiredFeatures"] is not None or step["chargedCost"] != 0 or step["predictionSequenceNumber"]:
                raise SmokeTestFailure(f"failed step revealed or charged something: {step}")
            if step["failureType"] == "TIMEOUT" and step["simulatedLatencyMs"] != timeouts[step["providerId"]]:
                raise SmokeTestFailure(f"timed-out step was not charged its timeout: {step}")
        if len(session["predictions"]) != len(successes) + 1 or session["accumulatedSimulatedMs"] != sum(
                s["simulatedLatencyMs"] for s in session["steps"]):
            raise SmokeTestFailure(f"inconsistent session after failures: {session['sessionId']}")
        if seen >= {"FAILURE", "TIMEOUT"}:
            break
    results.check(seen >= {"FAILURE", "TIMEOUT"},
                  "failed and timed-out calls reveal nothing, cost nothing, add their simulated time and are not retried")

    # 6: full-acquisition reference.
    full = sessions.play(records[0], "FULL_ACQUISITION")
    results.check([s["providerId"] for s in full["steps"]] == provider_ids
                  and full["stopReason"] == "ALL_PROVIDERS_ACQUIRED"
                  and len(full["predictions"]) == len(provider_ids) + 1,
                  "full acquisition acquires every provider with the same model and stops")

    # 7: no leaks anywhere. Every response of every session above was scanned and a leak would
    # already have stopped the test, so this is only a summary.
    results.note(f"no unacquired feature, label or demographic in any response of {sessions.count} MVP sessions")


def run_baseline_checks(api: str, config: dict, results: Results) -> None:
    """The comparison strategies and budgets: distinct, reproducible and explained."""
    provider_ids = [p["id"] for p in config["providers"]]
    repayment = provider_ids[0]
    sessions = Sessions(api, config)
    record = records_of("validation", 1)[0]

    status, policies = request("GET", f"{api}/api/v1/policies")
    presets = {p["id"]: p for p in policies["policies"]}
    expected = {"STATIC_IMPORTANCE", "REPAYMENT_FIRST", "COST_FIRST", "LATENCY_FIRST", "RANDOM", "SIMPLE_THRESHOLD",
                "INITIAL_ONLY"}
    results.check(status == 200 and expected <= set(presets)
                  and presets["REPAYMENT_FIRST"]["budget"]["maxAttempts"] == 1,
                  "GET /policies lists the comparison strategies, repayment first with a one-call budget")

    first = sessions.play(record, "REPAYMENT_FIRST")
    results.check([s["providerId"] for s in first["steps"]] == [repayment]
                  and first["stopReason"] == "BUDGET_EXHAUSTED"
                  and first["policy"]["budget"]["maxAttempts"] == 1,
                  "repayment first calls Repayment History once and stops on its budget")

    fixed = sessions.play(record, "FIXED_ORDER", budget={"maxAttempts": 2})
    full = sessions.play(record, "FULL_ACQUISITION")
    results.check(len(fixed["steps"]) == 2 and fixed["stopReason"] == "BUDGET_EXHAUSTED"
                  and len(full["steps"]) == len(provider_ids),
                  "with a budget, fixed order acquires less than full acquisition")

    cheap = sessions.play(record, "COST_FIRST", "costly-repayment-v1", budget={"maxCost": 2})
    results.check(repayment not in [s["providerId"] for s in cheap["steps"]] and cheap["totalCost"] <= 2,
                  "cost first avoids the expensive provider and keeps within a cost budget")

    initial = sessions.play(record, "INITIAL_ONLY")
    results.check(not initial["steps"] and initial["stopReason"] == "INITIAL_INFORMATION_ONLY",
                  "the initial-information reference never calls a provider")

    orders = [[s["providerId"] for s in sessions.play(record, "RANDOM")["steps"]] for _ in range(2)]
    results.check(orders[0] == orders[1] and sorted(orders[0]) == sorted(provider_ids),
                  "the random order is reproducible for the same record")

    threshold = sessions.play(record, "SIMPLE_THRESHOLD")
    probability = threshold["latestPrediction"]["probability"]
    p = min(max(probability, 1e-15), 1 - 1e-15)
    entropy = -(p * math.log2(p) + (1 - p) * math.log2(1 - p))
    limit = threshold["policy"]["parameters"]["entropyThresholdBits"]
    results.check((threshold["stopReason"] == "CONFIDENT_ENOUGH" and entropy <= limit)
                  or (threshold["stopReason"] == "ALL_PROVIDERS_ACQUIRED" and len(threshold["steps"]) == 3),
                  "the simple threshold stops only when the prediction is certain enough or nothing is left",
                  f"{threshold['stopReason']} at entropy {entropy:.3f}")
    results.note(f"no unacquired feature, label or demographic in any response of {sessions.count} baseline sessions")


def run_experiment_checks(api: str, config: dict, results: Results, evaluator: bool) -> None:
    """A small batch experiment, the account list and the session list."""
    provider_ids = [p["id"] for p in config["providers"]]
    hidden = [f for p in config["providers"] for f in p["features"]] + [config["dataset"]["targetColumn"]]

    status, records = request("GET", f"{api}/api/v1/records?size=5")
    initial = set(config["initialFeatures"])
    results.check(status == 200 and records["total"] > 0
                  and all(set(r["initialFeatures"]) == initial for r in records["records"]),
                  "GET /records lists records with their initial information only")

    status, listed = request("GET", f"{api}/api/v1/sessions?size=5")
    results.check(status == 200 and listed["total"] > 0 and listed["sessions"][0]["createdAt"]
                  >= listed["sessions"][-1]["createdAt"], "GET /sessions lists stored sessions, newest first")

    body = {"name": "smoke test", "records": {"mode": "SAMPLE", "sampleSize": 20, "seed": 1}, "replicates": 2,
            "scenarioIds": ["default-v1", "unreliable-v1"],
            "policies": [{"policyId": "ADAPTIVE"}, {"policyId": "FULL_ACQUISITION"}, {"policyId": "REPAYMENT_FIRST"}]}
    status, run = request("POST", f"{api}/api/v1/experiments", body)
    if status == 409:
        raise SmokeTestFailure("another experiment is running; wait for it to finish and run the smoke test again")
    results.check(status == 201 and run["totalUnits"] == 20 * (3 + 3 * 2),
                  "POST /experiments starts a run (one replicate where outcomes cannot differ)", f"{status} {run}")
    deadline = time.time() + 300
    while run["status"] in ("QUEUED", "RUNNING") and time.time() < deadline:
        time.sleep(1)
        _, run = request("GET", f"{api}/api/v1/experiments/{run['id']}")
    results.check(run["status"] == "COMPLETED" and run["doneUnits"] == run["totalUnits"] and run["failedUnits"] == 0
                  and run["modelVersion"] and run["referenceVersion"],
                  "the run completes every unit and records the model and reference versions",
                  f"{run['status']} {run['doneUnits']}/{run['totalUnits']} {run.get('error')}")

    # Deterministic units must equal interactive sessions of the same record, policy and scenario.
    _, page = request("GET", f"{api}/api/v1/experiments/{run['id']}/results?scenarioIndex=0&size=200")
    mismatches = []
    for unit in page["results"][:: max(1, len(page["results"]) // 6)]:
        policy = run["policies"][unit["policyIndex"]]["presetId"]
        _, final = request("POST", f"{api}/api/v1/sessions", {"recordId": unit["recordId"], "policyId": policy})
        for _ in range(len(provider_ids) + 2):
            _, step = request("POST", f"{api}/api/v1/sessions/{final['sessionId']}/advance")
            if step["outcome"] == "STOPPED":
                break
        _, final = request("GET", f"{api}/api/v1/sessions/{final['sessionId']}")
        same = ([s["providerId"] for s in unit["steps"]] == [s["providerId"] for s in final["steps"]]
                and abs(unit["finalProbability"] - final["latestPrediction"]["probability"]) < 1e-12
                and float(unit["totalCost"]) == float(final["totalCost"]))
        if not same:
            mismatches.append((policy, unit["recordId"]))
    results.check(not mismatches, "experiment units give the same results as interactive sessions", str(mismatches))

    _, summary = request("GET", f"{api}/api/v1/experiments/{run['id']}/summary")
    full = next(g for g in summary["groups"] if g["policyIndex"] == 1 and g["scenarioIndex"] == 0)
    results.check(len(summary["groups"]) == 6 and full["summary"]["cost"]["mean"] == len(provider_ids),
                  "the run summary has every policy and scenario (full acquisition costs every provider)")

    status, csv_text = request("GET", f"{api}/api/v1/experiments/{run['id']}/export?format=csv")
    lines = str(csv_text).strip().splitlines()
    exported = json.dumps(summary) + json.dumps(page) + str(csv_text)
    leaked_names = [name for name in hidden if name in exported]
    results.check(status == 200 and len(lines) == run["totalUnits"] + 1 and not leaked_names,
                  "the export has one line per unit and no feature values or labels", str(leaked_names))

    if evaluator:
        # The evaluator container evaluates completed validation runs by itself.
        deadline = time.time() + 180
        status, evaluation = request("GET", f"{api}/api/v1/experiments/{run['id']}/evaluation")
        while status == 404 and time.time() < deadline:
            time.sleep(3)
            status, evaluation = request("GET", f"{api}/api/v1/experiments/{run['id']}/evaluation")
        groups = evaluation.get("evaluation", {}).get("groups", []) if isinstance(evaluation, dict) else []
        text = json.dumps(evaluation)
        # 20 records with a few defaults give very wide ROC-AUC intervals, so this checks that the metrics are
        # stored with consistent intervals, not that the model is good on this small sample.
        results.check(status == 200 and evaluation["status"] == "OK" and len(groups) == 6
                      and all(0 <= m["low"] <= m["value"] <= m["high"] <= 1
                              for g in groups for m in (g["metrics"]["rocAuc"], g["metrics"]["prAuc"]))
                      and all(g["metrics"]["logLoss"]["value"] > 0 for g in groups)
                      and "recordId" not in text and "finalProbability" not in text,
                      "the evaluator stores label-based metrics with intervals (aggregates only)", f"{status} {text[:300]}")


def run_catalog_checks(api: str, config: dict, results: Results) -> None:
    """The scenario catalog: preserved presets, custom scenarios, deletion that keeps history."""
    provider_ids = [p["id"] for p in config["providers"]]
    repayment = provider_ids[0]
    sessions = Sessions(api, config)

    status, catalog = request("GET", f"{api}/api/v1/scenarios")
    presets = {s["id"]: s for s in catalog["scenarios"] if s["kind"] == "PRESET"}
    mismatches = []
    for path in sorted(ARCHIVED_SCENARIOS.glob("*.json")):
        original = json.loads(path.read_text(encoding="utf-8"))
        stored = presets.get(original["scenarioVersion"])
        if stored is None or stored["seed"] != original["seed"]:
            mismatches.append(original["scenarioVersion"])
            continue
        for provider in stored["providers"]:
            o = original["providers"][provider["id"]]
            expected = (float(o["cost"]), o["latencyMs"], o.get("latencyJitterMs", 0), o.get("timeoutMs"),
                        float(o["failureRate"]), o["available"])
            actual = (float(provider["cost"]), provider["latencyMs"], provider["latencyJitterMs"],
                      provider["timeoutMs"], float(provider["failureRate"]), provider["available"])
            if expected != actual:
                mismatches.append(f"{original['scenarioVersion']}/{provider['id']}")
    results.check(status == 200 and len(presets) >= 4 and not mismatches,
                  "the catalog presets have exactly the values of the original scenario files", str(mismatches))
    matrix = {"repayment-cost-2-v1", "repayment-cost-5-v1", "repayment-cost-20-v1", "payment-cost-5-v1",
              "repayment-latency-1s-v1", "repayment-latency-3s-v1", "repayment-latency-10s-v1",
              "billing-unavailable-v1", "payment-unavailable-v1", "only-billing-available-v1",
              "repayment-failure-10-v1", "repayment-failure-30-v1", "repayment-failure-50-v1",
              "repayment-timeouts-v1", "payment-timeouts-v1", "slow-expensive-repayment-v1", "cheap-alternatives-v1"}
    results.check(matrix <= set(presets), "the catalog holds the 17 presets of the experimental scenario matrix",
                  str(sorted(matrix - set(presets))))

    status, error = request("DELETE", f"{api}/api/v1/scenarios/default-v1")
    results.check(status == 409 and error_code(error) == "SCENARIO_PROTECTED", "a preset cannot be deleted (409)",
                  str(status))

    neutral = presets["default-v1"]
    settings = {p["id"]: {k: p[k] for k in ("cost", "latencyMs", "latencyJitterMs", "timeoutMs", "failureRate",
                                            "available")} for p in neutral["providers"]}
    invalid = {"displayName": "Smoke test", "providers": {**settings, repayment: {**settings[repayment], "cost": -1}}}
    status, error = request("POST", f"{api}/api/v1/scenarios", invalid)
    results.check(status == 400 and error_code(error) == "INVALID_SCENARIO"
                  and any(d.startswith(f"{repayment}: cost") for d in error.get("details", [])),
                  "an invalid custom scenario is refused with the invalid value named (400)", f"{status} {error}")

    copy = {"displayName": "Smoke test copy", "description": "Neutral providers, Repayment History unavailable",
            "providers": {**settings, repayment: {**settings[repayment], "available": False}}}
    status, created = request("POST", f"{api}/api/v1/scenarios", copy)
    results.check(status == 201 and created["id"].startswith("custom-") and created["kind"] == "CUSTOM",
                  "a custom scenario can be created as a modified copy of a preset (201)", f"{status} {created}")
    session = sessions.play(records_of("validation", 1)[0], "FULL_ACQUISITION", created["id"])
    results.check(session["scenarioVersion"] == created["id"]
                  and all(s["providerId"] != repayment for s in session["steps"]),
                  "a session runs with the custom scenario (unavailable provider never called)")

    status, _ = request("DELETE", f"{api}/api/v1/scenarios/{created['id']}")
    _, listed = request("GET", f"{api}/api/v1/scenarios")
    _, archived = request("GET", f"{api}/api/v1/scenarios/{created['id']}")
    _, kept = request("GET", f"{api}/api/v1/sessions/{session['sessionId']}")
    retry_status, retry = request("POST", f"{api}/api/v1/sessions", {
        "recordId": session["recordId"], "policyId": "FULL_ACQUISITION", "scenarioId": created["id"]})
    results.check(status == 204 and created["id"] not in [s["id"] for s in listed["scenarios"]]
                  and archived.get("archivedAt") is not None and kept.get("scenarioVersion") == created["id"]
                  and retry_status == 400 and error_code(retry) == "UNSUPPORTED_SCENARIO",
                  "a deleted custom scenario leaves the catalog but its sessions stay readable")


def is_development_stack(url: str) -> bool:
    """True for a local address on a port of the development stack (8080 backend, 4200 frontend)."""
    parts = urllib.parse.urlsplit(url)
    try:
        port = parts.port or (443 if parts.scheme == "https" else 80)
    except ValueError:
        return False
    return (parts.hostname or "").lower() in LOCAL_HOSTS and port in DEVELOPMENT_PORTS


def target_problem(args: argparse.Namespace) -> str | None:
    """Why the chosen target is refused, or None. The test writes data, so it never picks a target by itself."""
    if args.compose and (args.backend_url or args.frontend_url):
        return "--compose starts and tests its own copy; do not combine it with --backend-url or --frontend-url"
    if not args.compose and not args.backend_url:
        return ("no target given. Use --compose for a throwaway copy (recommended), or --backend-url with the address of "
                "a running test copy, e.g. http://localhost:18080 after `python scripts/test_stack.py up`")
    for url in (args.backend_url, args.frontend_url):
        if url and is_development_stack(url) and not args.allow_development_stack:
            return (f"{url} is the development stack, and the smoke test would write sessions, scenarios and an "
                    "experiment run into its database. Use --compose instead, or add --allow-development-stack if "
                    "this is really intended")
    return None


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--compose", action="store_true",
                        help="test a throwaway copy of all services (scripts/test_stack.py), deleted afterwards")
    parser.add_argument("--keep-running", action="store_true", help="with --compose, keep the test copy")
    parser.add_argument("--backend-url", default=None,
                        help="address of a running copy to test instead, e.g. http://localhost:18080")
    parser.add_argument("--frontend-url", default=None,
                        help="optional, with --backend-url: also test through this frontend (its nginx proxy)")
    parser.add_argument("--allow-development-stack", action="store_true",
                        help="allow the development stack (ports 8080, 4200) as target; it writes into its database")
    parser.add_argument("--timeout", type=float, default=180, help="seconds to wait for the services to start")
    args = parser.parse_args(argv)
    problem = target_problem(args)
    if problem:
        print(f"Refusing to run: {problem}", file=sys.stderr)
        return 2
    if args.compose:
        args.backend_url, args.frontend_url = test_stack.BACKEND_URL, test_stack.FRONTEND_URL

    config = json.loads(FEATURE_CONFIG.read_text(encoding="utf-8"))
    results = Results()
    started = False
    try:
        if args.compose:
            started = True  # also clean up a partly started copy
            try:
                test_stack.up()
            except test_stack.StackError as error:
                raise SmokeTestFailure(str(error)) from error

        print("Checking services")
        wait_until_up(f"{args.backend_url}/actuator/health", args.timeout)
        results.note("backend is up")
        api = args.backend_url
        served = False
        if args.frontend_url:
            try:
                status, page = request("GET", args.frontend_url)
                served = status == 200 and "<title>Provider-Aware Acquisition</title>" in str(page)
            except (urllib.error.URLError, ConnectionError, TimeoutError):
                served = False
        if args.compose:
            # With Docker Compose the frontend container is part of the platform, so it must serve the page.
            results.check(served, f"frontend page is served at {args.frontend_url}")
        elif not served:
            print(f"  SKIP  no frontend {'reachable at ' + args.frontend_url if args.frontend_url else 'given'}; "
                  "using the backend directly")
        if served:
            api = args.frontend_url

        print(f"Running a fixed-order session through {api}")
        run_session(api, config, results)
        print(f"Running the MVP checks through {api}")
        run_mvp_checks(api, config, results)
        print(f"Running the comparison strategy checks through {api}")
        run_baseline_checks(api, config, results)
        print(f"Running the experiment checks through {api}")
        run_experiment_checks(api, config, results, evaluator=args.compose)
        print(f"Running the scenario catalog checks through {api}")
        run_catalog_checks(api, config, results)
    except (SmokeTestFailure, subprocess.CalledProcessError, urllib.error.URLError, ConnectionError,
            TimeoutError) as failure:
        print(f"  FAIL  {failure}")
        print(f"Smoke test FAILED after {results.passed} passed checks")
        return 1
    finally:
        if started and not args.keep_running:
            test_stack.down()

    print(f"Smoke test passed: {results.passed} checks")
    return 0


if __name__ == "__main__":
    sys.exit(main())
