"""A separate, throwaway copy of the whole application for automated tests.

The smoke test and the browser tests create sessions, scenarios and experiment runs. They run against
this copy, which has its own Docker Compose project, its own empty database, other ports and its own image
tags (`:test` instead of `:local`), so neither the data nor the images of the development stack are ever
touched. `down` deletes the copy together with its database.

    python scripts/test_stack.py up       # build and start the copy, wait until it is ready
    python scripts/test_stack.py e2e      # start it, run the browser tests (Playwright), delete it
    python scripts/test_stack.py down     # stop it and delete its database

Ports of the copy: frontend http://localhost:14200, backend http://localhost:18080, PostgreSQL 15432.
It needs the generated data and model files (see REQUIRED). Uses only the Python standard library.
"""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
PROJECT = "provider-aware-acquisition-test"
PORTS = {"POSTGRES_PORT": "15432", "BACKEND_PORT": "18080", "FRONTEND_PORT": "14200"}
# Images of the copy are tagged :test, so building it never replaces the :local images of the development stack.
ENVIRONMENT = {**PORTS, "IMAGE_TAG": "test"}
BACKEND_URL = f"http://localhost:{PORTS['BACKEND_PORT']}"
FRONTEND_URL = f"http://localhost:{PORTS['FRONTEND_PORT']}"
REQUIRED = [
    REPO_ROOT / "data" / "features" / "validation.csv",
    REPO_ROOT / "data" / "labels" / "validation.csv",
    REPO_ROOT / "ml-service" / "artifacts" / "deployed.json",
    REPO_ROOT / "ml-service" / "artifacts" / "value-reference" / "metadata.json",
]


class StackError(RuntimeError):
    pass


def compose(*args: str) -> None:
    command = ["docker", "compose", "--project-name", PROJECT, "--profile", "app", *args]
    print(f"$ {' '.join(command)}", flush=True)
    subprocess.run(command, cwd=REPO_ROOT, check=True, env={**os.environ, **ENVIRONMENT})


def wait_until_ready(timeout: float = 180) -> None:
    """Docker reports the backend as started before it accepts requests (it has no health check), so
    wait until its health endpoint is UP and the frontend's web server reaches it."""
    deadline = time.monotonic() + timeout
    urls = [f"{BACKEND_URL}/actuator/health", f"{FRONTEND_URL}/api/v1/records?page=0&size=1"]
    while True:
        try:
            if all(urllib.request.urlopen(url, timeout=5).status == 200 for url in urls):
                return
        except (urllib.error.URLError, ConnectionError, TimeoutError):
            pass
        if time.monotonic() > deadline:
            raise StackError(f"the test copy did not become ready within {timeout:.0f} s")
        time.sleep(2)


def up() -> None:
    missing = [str(p.relative_to(REPO_ROOT)) for p in REQUIRED if not p.exists()]
    if missing:
        raise StackError(f"generate these files first: {missing}")
    compose("up", "-d", "--build", "--wait")
    wait_until_ready()


def down() -> None:
    compose("down", "--volumes", "--remove-orphans")


def e2e(keep_running: bool = False) -> int:
    npm = shutil.which("npm")
    if npm is None:
        raise StackError("npm is not installed")
    up()
    try:
        result = subprocess.run([npm, "run", "e2e"], cwd=REPO_ROOT / "frontend",
                                env={**os.environ, "E2E_BASE_URL": FRONTEND_URL})
        return result.returncode
    finally:
        if not keep_running:
            down()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["up", "down", "e2e"])
    parser.add_argument("--keep-running", action="store_true", help="with e2e, do not delete the copy afterwards")
    args = parser.parse_args(argv)
    try:
        if args.command == "up":
            up()
            print(f"Test copy running: {FRONTEND_URL} (backend {BACKEND_URL})")
        elif args.command == "down":
            down()
        else:
            return e2e(args.keep_running)
    except (StackError, subprocess.CalledProcessError) as error:
        print(f"FAILED: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
