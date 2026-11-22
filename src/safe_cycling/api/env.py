"""Small helpers for reading typed settings from environment variables."""

from __future__ import annotations

import logging
import os

logger = logging.getLogger("routing_server.env")

_FALSE_VALUES = frozenset({"0", "false", "no", "off"})


def env_float(name: str, default: float, *, positive: bool = False) -> float:
    """Read a float; invalid (or, with ``positive``, non-positive) values fall back."""
    raw = os.getenv(name, "").strip()
    if not raw:
        return default
    try:
        value = float(raw)
    except ValueError:
        logger.warning("Ignoring invalid %s=%r", name, raw)
        return default
    if positive and not value > 0:
        logger.warning("Ignoring non-positive %s=%r", name, raw)
        return default
    return value


def env_flag(name: str, default: bool) -> bool:
    """Read a boolean switch; ``0/false/no/off`` disable, anything else enables."""
    raw = os.getenv(name, "").strip().lower()
    if not raw:
        return default
    return raw not in _FALSE_VALUES
