"""Coefficient-based adjusted-score calculation for GraphHopper imports."""

from __future__ import annotations

import json
import math
import re
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Mapping

DEFAULT_FEATURE_ORDER = [
    "maxspeed_score",
    "lane_score_normalized",
    "has_parking",
    "is_crossing",
]

DEFAULT_LANE_TYPE_ORDER = [
    "cycle_lane",
    "safety_lane",
    "separated_lane",
    "shared_lane",
]


@dataclass(frozen=True)
class CoefficientConfig:
    """Versioned coefficient config independent of sklearn."""

    version: str
    feature_order: list[str] = field(default_factory=lambda: list(DEFAULT_FEATURE_ORDER))
    lane_type_order: list[str] = field(default_factory=lambda: list(DEFAULT_LANE_TYPE_ORDER))
    lane_models: dict[str, dict[str, Any]] = field(default_factory=dict)
    overrides: dict[str, float] = field(default_factory=dict)
    clamp: tuple[float, float] = (0.0, 1.0)
    default_score: float | None = None
    scaling: dict[str, Any] = field(default_factory=dict)
    term_scaling: dict[str, Any] = field(default_factory=dict)


def load_coefficient_config(path: str | Path) -> CoefficientConfig:
    """Load a coefficient config from JSON."""
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    clamp = data.get("clamp", [0.0, 1.0])
    if len(clamp) != 2:
        raise ValueError("coefficient config 'clamp' must contain [min, max]")

    return CoefficientConfig(
        version=str(data.get("version", "unknown")),
        feature_order=list(data.get("feature_order", DEFAULT_FEATURE_ORDER)),
        lane_type_order=list(data.get("lane_type_order", DEFAULT_LANE_TYPE_ORDER)),
        lane_models=dict(data.get("lane_models", {})),
        overrides={k: float(v) for k, v in data.get("overrides", {}).items()},
        clamp=(float(clamp[0]), float(clamp[1])),
        default_score=(
            None if data.get("default_score") is None else float(data.get("default_score"))
        ),
        scaling=dict(data.get("scaling", {})),
        term_scaling=dict(data.get("term_scaling", {})),
    )


class SafeCyclingScorer:
    """Apply versioned regression coefficients to one edge feature vector."""

    def __init__(self, config: CoefficientConfig):
        self.config = config

    def score_edge(
        self,
        features: Mapping[str, Any],
        lane_flags: Mapping[str, Any],
    ) -> float | None:
        """Return adjusted_score for one edge, applying overrides last."""
        lane_type = self._active_lane_type(lane_flags)
        score = self.config.default_score

        if lane_type is not None:
            model = self.config.lane_models.get(lane_type)
            if model is None:
                raise ValueError(f"No coefficient model configured for {lane_type!r}")
            score = self._predict(model, features)

        for flag_name, override_score in self.config.overrides.items():
            if _truthy(lane_flags.get(flag_name, features.get(flag_name, 0))):
                score = override_score

        if score is None:
            return None
        return self._clamp(score)

    def _active_lane_type(self, lane_flags: Mapping[str, Any]) -> str | None:
        active_lane_type = None
        for lane_type in self.config.lane_type_order:
            if _truthy(lane_flags.get(lane_type, 0)):
                active_lane_type = lane_type
        return active_lane_type

    def _predict(self, model: Mapping[str, Any], raw_features: Mapping[str, Any]) -> float:
        features = self._scaled_features(raw_features)
        score = float(model.get("intercept", 0.0))

        terms = model.get("terms", {})
        if not isinstance(terms, Mapping):
            raise ValueError("coefficient model 'terms' must be an object")

        term_scaling = dict(model.get("term_scaling") or self.config.term_scaling)
        for term_name, coefficient in terms.items():
            term_value = _evaluate_term(str(term_name), features)
            term_value = self._scaled_term(str(term_name), term_value, term_scaling)
            score += float(coefficient) * term_value
        return score

    def _scaled_features(self, raw_features: Mapping[str, Any]) -> dict[str, float]:
        features = {
            name: _coerce_float(raw_features.get(name, 0.0))
            for name in self.config.feature_order
        }
        scaling = self.config.scaling
        if not scaling.get("enabled", False):
            return features

        scaling_features = scaling.get("features", {})
        for name, params in scaling_features.items():
            if name not in features:
                continue
            mean = _coerce_float(params.get("mean", 0.0))
            scale = _coerce_float(params.get("scale", 1.0))
            if scale == 0:
                raise ValueError(f"Scaling for feature {name!r} has scale=0")
            features[name] = (features[name] - mean) / scale
        return features

    def _scaled_term(
        self, term_name: str, value: float, term_scaling: Mapping[str, Any]
    ) -> float:
        if not term_scaling.get("enabled", False):
            return value

        normalized_name = term_name.split("__")[-1].strip()
        term_params = term_scaling.get("terms", {}).get(term_name)
        if term_params is None:
            term_params = term_scaling.get("terms", {}).get(normalized_name)
        if term_params is None:
            return value

        mean = _coerce_float(term_params.get("mean", 0.0))
        scale = _coerce_float(term_params.get("scale", 1.0))
        if scale == 0:
            raise ValueError(f"Term scaling for {term_name!r} has scale=0")
        return (value - mean) / scale

    def _clamp(self, score: float) -> float:
        if math.isnan(score):
            return self.config.clamp[1]
        low, high = self.config.clamp
        return min(high, max(low, score))


def _evaluate_term(term_name: str, features: Mapping[str, float]) -> float:
    """Evaluate sklearn-style term names such as 'a b' or 'poly__a b'."""
    normalized = term_name.split("__")[-1].strip()
    if normalized in ("", "1", "bias", "intercept"):
        return 1.0

    parts = [part for part in re.split(r"[\s:*]+", normalized) if part]
    if not parts:
        return 1.0

    value = 1.0
    for part in parts:
        if "^" in part:
            feature_name, exponent = part.split("^", 1)
            value *= features.get(feature_name, 0.0) ** int(exponent)
        elif not part.isdigit():
            value *= features.get(part, 0.0)
    return value


def _truthy(value: Any) -> bool:
    if isinstance(value, str):
        return value.strip().lower() in {"1", "true", "yes", "y"}
    return bool(value)


def _coerce_float(value: Any) -> float:
    if value is None:
        return 0.0
    try:
        parsed = float(value)
    except (TypeError, ValueError):
        return 0.0
    if math.isnan(parsed):
        return 0.0
    return parsed
