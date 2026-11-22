from pathlib import Path

import joblib
import pandas as pd
import pytest

from safe_cycling.graphhopper.scoring import SafeCyclingScorer, load_coefficient_config

FEATURES = ["maxspeed_score", "lane_score_normalized", "has_parking", "is_crossing"]


@pytest.mark.parametrize(
    "feature_row",
    [
        {
            "maxspeed_score": 0.3,
            "lane_score_normalized": 0.2,
            "has_parking": 0,
            "is_crossing": 0,
        },
        {
            "maxspeed_score": 0.5,
            "lane_score_normalized": 0.4,
            "has_parking": 1,
            "is_crossing": 0,
        },
        {
            "maxspeed_score": 0.7,
            "lane_score_normalized": 0.6,
            "has_parking": 0,
            "is_crossing": 1,
        },
    ],
)
def test_exported_coefficients_match_pickled_sklearn_models(feature_row):
    model_path = Path("src/safe_cycling/analysis/adjustment_models.pkl")
    coefficient_path = Path("config/graphhopper/safe_cycling_coefficients.json")
    artifact = joblib.load(model_path)
    models = artifact.get("lane_models", artifact)
    scorer = SafeCyclingScorer(load_coefficient_config(coefficient_path))

    frame = pd.DataFrame([feature_row], columns=FEATURES)
    for lane_type, model in models.items():
        expected = float(model.predict(frame)[0].clip(0, 1))
        actual = scorer.score_edge(feature_row, {lane_type: 1})
        assert actual == pytest.approx(expected)
