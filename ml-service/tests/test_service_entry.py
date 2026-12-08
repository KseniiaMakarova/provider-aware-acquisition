"""Command-line options of the inference service."""

import pytest

from ml_service.inference.__main__ import APP_FACTORY, parse_args


def test_defaults(monkeypatch):
    monkeypatch.delenv("ML_WORKERS", raising=False)
    args = parse_args([])
    assert (args.host, args.port, args.workers) == ("127.0.0.1", 8000, 1)


def test_workers_from_the_environment_or_the_option(monkeypatch):
    monkeypatch.setenv("ML_WORKERS", "4")
    assert parse_args([]).workers == 4
    assert parse_args(["--workers", "2"]).workers == 2


@pytest.mark.parametrize("workers", ["0", "65"])
def test_invalid_worker_counts_are_refused(workers):
    with pytest.raises(SystemExit):
        parse_args(["--workers", workers])


def test_the_factory_path_names_the_app_factory():
    module, name = APP_FACTORY.split(":")
    assert getattr(__import__(module, fromlist=[name]), name).__name__ == "create_app"
