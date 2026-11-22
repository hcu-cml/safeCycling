#!/usr/bin/env python3
"""Export sklearn adjustment model pickle to GraphHopper coefficient JSON."""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from pathlib import Path
from typing import Any

import joblib

REPO_ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO_ROOT / "src"))

from safe_cycling.graphhopper.scoring import (  # noqa: E402
    DEFAULT_FEATURE_ORDER,
    DEFAULT_LANE_TYPE_ORDER,
)


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Export safe-cycling adjusted-score coefficients from sklearn pickle."
    )
    parser.add_argument(
        "--model-path",
        default="src/safe_cycling/analysis/adjustment_models.pkl",
        help="Path to adjustment_models.pkl",
    )
    parser.add_argument(
        "--output",
        default="config/graphhopper/safe_cycling_coefficients.json",
        help="Output JSON file",
    )
    args = parser.parse_args()

    model_path = Path(args.model_path).resolve()
    output_path = Path(args.output).resolve()
    output_path.parent.mkdir(parents=True, exist_ok=True)

    config = export_model_pickle(model_path)
    output_path.write_text(json.dumps(config, indent=2, sort_keys=True), encoding="utf-8")
    print(f"Wrote GraphHopper coefficient config to {output_path}")


def export_model_pickle(model_path: Path) -> dict[str, Any]:
    artifact = joblib.load(model_path)
    if not isinstance(artifact, dict):
        raise TypeError(f"Expected dict in {model_path}, got {type(artifact)!r}")

    if artifact.get("model_spec") == "pooled_lane_ols":
        models = artifact.get("lane_models", {})
        training_hash = str(artifact.get("training_sha256", "unknown"))[:12]
        version = f"pooled-lane-ols-{training_hash}"
    else:
        # Backward-compatible support for the former lane -> sklearn Pipeline pickle.
        models = artifact
        version = f"adjustment-models-{_sha256_short(model_path)}"

    lane_models: dict[str, Any] = {}
    for lane_type in DEFAULT_LANE_TYPE_ORDER:
        if lane_type not in models:
            raise KeyError(f"Missing lane model {lane_type!r} in {model_path}")
        model = models[lane_type]
        if hasattr(model, "feature_names") and hasattr(model, "coefficients"):
            lane_models[lane_type] = _export_lane_equation(model)
        else:
            lane_models[lane_type] = _export_pipeline(model)

    return {
        "version": version,
        "source_model_path": _display_path(model_path),
        "feature_order": list(DEFAULT_FEATURE_ORDER),
        "lane_type_order": list(DEFAULT_LANE_TYPE_ORDER),
        "scaling": {"enabled": False, "features": {}},
        "term_scaling": {"enabled": False, "terms": {}},
        "lane_models": lane_models,
        "overrides": {
            "independent_lane": 0.0,
            "push_lane": 0.0,
            "banned_lane": 1.0,
        },
        "default_score": 1.0,
        "clamp": [0.0, 1.0],
    }


def _export_lane_equation(model: Any) -> dict[str, Any]:
    names = list(model.feature_names)
    coefficients = [float(value) for value in model.coefficients]
    if len(names) != len(coefficients):
        raise ValueError("Lane equation feature and coefficient counts differ")
    return {
        "intercept": float(model.intercept),
        "terms": dict(zip(names, coefficients, strict=True)),
    }


def _export_pipeline(model: Any) -> dict[str, Any]:
    named_steps = getattr(model, "named_steps", {})
    ct = named_steps.get("ct")
    linreg = named_steps.get("linreg")
    scaler = named_steps.get("scaler")
    if ct is None or linreg is None:
        raise TypeError("Expected sklearn Pipeline with 'ct' and 'linreg' steps")

    term_names = [_strip_transformer_prefix(name) for name in ct.get_feature_names_out()]
    coefficients = [float(value) for value in linreg.coef_]
    if len(term_names) != len(coefficients):
        raise ValueError("Feature term count and coefficient count differ")

    exported = {
        "intercept": float(linreg.intercept_),
        "terms": dict(zip(term_names, coefficients, strict=True)),
    }

    if scaler is not None:
        means = [float(value) for value in scaler.mean_]
        scales = [float(value) for value in scaler.scale_]
        if len(term_names) != len(means) or len(term_names) != len(scales):
            raise ValueError("Scaler statistics do not match feature term count")
        exported["term_scaling"] = {
            "enabled": True,
            "terms": {
                term_name: {"mean": mean, "scale": scale}
                for term_name, mean, scale in zip(term_names, means, scales, strict=True)
            },
        }

    return exported


def _strip_transformer_prefix(name: str) -> str:
    return name.split("__")[-1]


def _sha256_short(path: Path) -> str:
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    return digest[:12]


def _display_path(path: Path) -> str:
    try:
        return str(path.relative_to(REPO_ROOT))
    except ValueError:
        return str(path)


if __name__ == "__main__":
    main()
