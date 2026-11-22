from __future__ import annotations

import numpy as np
import pandas as pd
import pytest
import sklearn

from safe_cycling.analysis.adjustment import Adjustment
from safe_cycling.config import load_config


@pytest.fixture(scope="module")
def adjustment() -> Adjustment:
    config = load_config("config/network.ini")
    config.adjustment.print_metrics = False
    config.adjustment.recalculate_model = False
    fitted = Adjustment(config=config)
    fitted.fit()
    return fitted


def test_derived_lane_equations_match_single_pooled_fit(adjustment: Adjustment):
    assert adjustment.pooled_model is not None
    for lane_type in adjustment.bike_path_types:
        rows = adjustment.df[adjustment.df["BikePathType"] == lane_type].copy()
        design = adjustment.build_pooled_design(rows)
        pooled = adjustment.pooled_model.predict(design)
        derived = adjustment.models[lane_type].predict(rows[adjustment.core_cols])
        np.testing.assert_allclose(derived, pooled, atol=1e-12, rtol=0)


def test_pooled_artifact_records_training_and_model_identity(adjustment: Adjustment):
    artifact = adjustment.model_artifact
    assert artifact is not None
    assert artifact["model_spec"] == "pooled_lane_ols"
    assert len(artifact["training_sha256"]) == 64
    assert artifact["sklearn_version"] == sklearn.__version__
    assert len(artifact["design_columns"]) == 19
    assert artifact["reference_lane"] == "cycle_lane"


def test_adjust_scores_resets_stale_values_and_applies_overrides(adjustment: Adjustment):
    frame = pd.DataFrame(
        {
            "maxspeed_score": [0.3, 0.0, 0.0, 0.0],
            "lane_score_normalized": [0.25, 0.0, 0.0, 0.0],
            "has_parking": [0, 0, 0, 0],
            "is_crossing": [0, 0, 0, 0],
            "cycle_lane": [1, 0, 0, 0],
            "safety_lane": [0, 0, 0, 0],
            "separated_lane": [0, 0, 0, 0],
            "shared_lane": [0, 0, 0, 0],
            "independent_lane": [0, 1, 0, 0],
            "push_lane": [0, 0, 1, 0],
            "banned_lane": [0, 0, 0, 1],
            "adjusted_score": [99.0, 99.0, 99.0, 99.0],
        }
    )
    result = adjustment.adjust_scores(frame)
    assert 0 <= result.loc[0, "adjusted_score"] <= 1
    assert result.loc[1, "adjusted_score"] == 0.0
    assert result.loc[2, "adjusted_score"] == 0.0
    assert result.loc[3, "adjusted_score"] == 1.0
