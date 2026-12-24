"""Shared Sentry SDK initialization for HORUS Python lab and desktop GUI."""
from __future__ import annotations

import os

import sentry_sdk

_DEFAULT_DSN = "https://4c62085984b7deff308dc6255f29531d@o4512618183786496.ingest.de.sentry.io/4512618284318800"
_INITIALIZED = False


def init_sentry() -> None:
    """Initialize Sentry once using SENTRY_DSN / SENTRY_ENVIRONMENT."""
    global _INITIALIZED
    if _INITIALIZED:
        return

    environment = os.environ.get("SENTRY_ENVIRONMENT", "development")
    is_dev = environment == "development"
    sample_rate = 1.0 if is_dev else 0.1

    sentry_sdk.init(
        dsn=os.environ.get("SENTRY_DSN", _DEFAULT_DSN),
        environment=environment,
        data_collection={"user_info": False},
        traces_sample_rate=sample_rate,
        profile_session_sample_rate=sample_rate,
        profile_lifecycle="trace",
    )
    _INITIALIZED = True
