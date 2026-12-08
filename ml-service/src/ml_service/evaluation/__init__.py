"""Offline evaluation of experiment runs with held-out labels.

This package is offline code: it reads a label-only file (``data/labels/<split>.csv``) and the
results of a run from the backend API, computes label-based quality metrics with paired bootstrap
intervals, and sends back aggregates only. Labels never go to the backend, the ML service or the
frontend. The inference service never imports this package.
"""
