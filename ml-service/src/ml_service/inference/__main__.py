"""Run the inference service:  python -m ml_service.inference [--host HOST] [--port PORT] [--workers N]

With more than one worker, each worker is a separate process with its own copy of the model and
the value reference, so requests run in parallel (one Python process serves one request at a
time for CPU-bound work). The default number of workers comes from the ML_WORKERS environment
variable, or 1.
"""

import argparse
import os

import uvicorn

from ml_service.inference.app import create_app

APP_FACTORY = "ml_service.inference.app:create_app"


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Run the ML inference service")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument("--workers", type=int, default=int(os.environ.get("ML_WORKERS", "1")),
                        help="worker processes (default: ML_WORKERS or 1)")
    args = parser.parse_args(argv)
    if not 1 <= args.workers <= 64:
        parser.error("--workers must be between 1 and 64")
    return args


def main(argv: list[str] | None = None) -> None:
    args = parse_args(argv)
    if args.workers == 1:
        uvicorn.run(create_app(), host=args.host, port=args.port)
    else:
        # Fail fast in the parent if the artifacts are invalid, then start the workers.
        create_app()
        uvicorn.run(APP_FACTORY, factory=True, host=args.host, port=args.port, workers=args.workers)


if __name__ == "__main__":
    main()
