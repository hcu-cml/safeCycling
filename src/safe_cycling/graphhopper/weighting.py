"""Safe-cycling route weighting used by the GraphHopper integration tests."""

from __future__ import annotations

import math


def evaluate_safe_cycling_weight(
    length: float,
    score: float | None,
    x: float,
    y: float,
    *,
    crossing_length_m: float = 0.0,
    crossing_score_delta: float = 0.0,
    push_lane: bool = False,
    push_penalty_factor: float = 1000.0,
) -> float:
    """Return the current safe-cycling edge weight for one edge.

    This mirrors the Java GraphHopper custom weighting so the formula can be
    tested from Python without loading a graph.
    """
    length = float(length or 1.0)
    if push_lane:
        return length * push_penalty_factor

    if score is None:
        normalized_score = float("inf")
    else:
        try:
            normalized_score = float(score)
        except (TypeError, ValueError):
            normalized_score = float("inf")

    if math.isnan(normalized_score):
        normalized_score = float("inf")
    elif normalized_score < 0:
        normalized_score = 0.0

    eps = 1e-9
    if abs(x - 1.0) < eps and 0.0 - eps <= y <= 1.0 + eps:
        return max(
            0.0,
            length * (1.0 + y * normalized_score)
            + y * crossing_length_m * crossing_score_delta,
        )

    if abs(y - 1.0) < eps and 0.0 - eps <= x <= 1.0 + eps:
        return max(
            0.0,
            length * (x + normalized_score)
            + crossing_length_m * crossing_score_delta,
        )

    return length
