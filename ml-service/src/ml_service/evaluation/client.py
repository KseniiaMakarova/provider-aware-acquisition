"""Talks to the backend API: creates and reads runs and their results, stores evaluations (aggregates only)."""

from __future__ import annotations

import json
import urllib.error
import urllib.request


class BackendClient:

    def __init__(self, base_url: str, timeout: float = 120):
        self.base = base_url.rstrip("/")
        self.timeout = timeout

    def _request(self, method: str, path: str, body: dict | None = None) -> dict | list | None:
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self.base + path, data=data, method=method,
                                         headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(request, timeout=self.timeout) as response:
            text = response.read().decode()
        return json.loads(text) if text else None

    def run(self, run_id: str) -> dict:
        return self._request("GET", f"/api/v1/experiments/{run_id}")

    def results(self, run_id: str) -> list[dict]:
        return self._request("GET", f"/api/v1/experiments/{run_id}/export?format=json")["results"]

    def create_run(self, request: dict) -> dict:
        return self._request("POST", "/api/v1/experiments", request)

    def preview(self, request: dict) -> dict:
        """The backend's validation of a run request: exact unit counts and hash; nothing is started."""
        return self._request("POST", "/api/v1/experiments/preview", request)

    def summary(self, run_id: str) -> dict:
        """Operational aggregates (cost, time, calls, stop reasons, provider use); no labels."""
        return self._request("GET", f"/api/v1/experiments/{run_id}/summary")

    def evaluation(self, run_id: str) -> dict:
        """The stored evaluation of a run (label-based aggregates computed by the evaluator)."""
        return self._request("GET", f"/api/v1/experiments/{run_id}/evaluation")

    def store_evaluation(self, run_id: str, payload: dict) -> None:
        self._request("PUT", f"/api/v1/experiments/{run_id}/evaluation", payload)

    def mark_unevaluable(self, run_id: str, reason: str) -> None:
        """Stores why a run cannot be evaluated, so the watcher does not try it again and again."""
        self._request("PUT", f"/api/v1/experiments/{run_id}/evaluation", {"error": reason})

    def runs_to_evaluate(self, splits: tuple[str, ...]) -> list[str]:
        runs = self._request("GET", "/api/v1/experiments?limit=200")["experiments"]
        return [r["id"] for r in runs
                if r["status"] == "COMPLETED" and r["datasetSplit"] in splits and not r.get("evaluated")]
