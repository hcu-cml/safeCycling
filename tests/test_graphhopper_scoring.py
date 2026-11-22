import pytest

from safe_cycling.graphhopper.scoring import CoefficientConfig, SafeCyclingScorer
from safe_cycling.graphhopper.weighting import evaluate_safe_cycling_weight


def test_safe_cycling_scorer_applies_interactions_and_clamp():
    config = CoefficientConfig(
        version="test",
        lane_models={
            "cycle_lane": {
                "intercept": 0.2,
                "terms": {
                    "maxspeed_score": 0.5,
                    "maxspeed_score lane_score_normalized": 0.5,
                },
            }
        },
    )
    scorer = SafeCyclingScorer(config)

    score = scorer.score_edge(
        {
            "maxspeed_score": 0.8,
            "lane_score_normalized": 0.5,
            "has_parking": 0,
            "is_crossing": 0,
        },
        {"cycle_lane": 1},
    )

    assert score == 0.8


def test_safe_cycling_scorer_applies_overrides_after_regression():
    config = CoefficientConfig(
        version="test",
        lane_models={"cycle_lane": {"intercept": 0.25, "terms": {}}},
        overrides={"independent_lane": 0.0, "banned_lane": 1.0},
    )
    scorer = SafeCyclingScorer(config)

    score = scorer.score_edge(
        {"maxspeed_score": 0.1},
        {"cycle_lane": 1, "independent_lane": 1, "banned_lane": 1},
    )

    assert score == 1.0


def test_safe_cycling_scorer_uses_last_active_lane_type_like_adjustment_loop():
    config = CoefficientConfig(
        version="test",
        lane_models={
            "cycle_lane": {"intercept": 0.25, "terms": {}},
            "safety_lane": {"intercept": 0.75, "terms": {}},
        },
    )
    scorer = SafeCyclingScorer(config)

    score = scorer.score_edge({}, {"cycle_lane": 1, "safety_lane": 1})

    assert score == 0.75


def test_safe_cycling_scorer_supports_squared_polynomial_terms():
    config = CoefficientConfig(
        version="test",
        lane_models={
            "shared_lane": {
                "intercept": 0.0,
                "terms": {"maxspeed_score^2": 1.0},
            }
        },
    )
    scorer = SafeCyclingScorer(config)

    score = scorer.score_edge({"maxspeed_score": 0.5}, {"shared_lane": 1})

    assert score == 0.25


def test_safe_cycling_scorer_supports_term_scaling():
    config = CoefficientConfig(
        version="test",
        lane_models={
            "shared_lane": {
                "intercept": 0.0,
                "terms": {"maxspeed_score lane_score_normalized": 1.0},
            }
        },
        term_scaling={
            "enabled": True,
            "terms": {
                "maxspeed_score lane_score_normalized": {
                    "mean": 0.1,
                    "scale": 0.2,
                }
            },
        },
    )
    scorer = SafeCyclingScorer(config)

    score = scorer.score_edge(
        {"maxspeed_score": 0.5, "lane_score_normalized": 0.5},
        {"shared_lane": 1},
    )

    assert score == pytest.approx(0.75)


def test_safe_cycling_weighting_matches_slider_regions():
    assert evaluate_safe_cycling_weight(100.0, 0.4, 1.0, 0.0) == 100.0
    assert evaluate_safe_cycling_weight(100.0, 0.4, 1.0, 1.0) == 140.0
    assert evaluate_safe_cycling_weight(100.0, 0.4, 0.0, 1.0) == 40.0


def test_safe_cycling_weighting_applies_crossing_score_delta_locally():
    assert (
        evaluate_safe_cycling_weight(
            100.0,
            0.4,
            1.0,
            1.0,
            crossing_length_m=40.0,
            crossing_score_delta=0.2,
        )
        == 148.0
    )
    assert (
        evaluate_safe_cycling_weight(
            100.0,
            0.4,
            0.0,
            1.0,
            crossing_length_m=40.0,
            crossing_score_delta=-0.1,
        )
        == 36.0
    )


def test_safe_cycling_weighting_keeps_push_lane_finite():
    assert evaluate_safe_cycling_weight(
        12.0,
        0.0,
        0.0,
        1.0,
        push_lane=True,
    ) == 12000.0


def test_unsplit_crossing_exposure_and_length_weighted_adjustment():
    import geopandas as gpd
    from shapely.geometry import LineString, Point

    from safe_cycling.config import Config
    from safe_cycling.processing.infrastructure_classifier import InfrastructureClassifier

    config = Config()
    config.scoring.buffer_distance = 20.0
    config.scoring.split_edges_at_crossings = False

    edges_gdf = gpd.GeoDataFrame(
        {
            "osmid": [101, 102],
            "u": [1, 2],
            "v": [2, 3],
            "key": [0, 0],
            "length": [100.0, 100.0],
        },
        geometry=[
            LineString([(0.0, 0.0), (100.0, 0.0)]),
            LineString([(200.0, 0.0), (300.0, 0.0)]),
        ],
        crs="EPSG:25832",
    )
    nodes_gdf = gpd.GeoDataFrame(
        {"highway": ["crossing"]},
        geometry=[Point(50.0, 0.0)],
        crs="EPSG:25832",
    )

    classifier = InfrastructureClassifier(config=config)
    result = classifier.detect_crossings(edges_gdf, nodes_gdf, split_edges=False)

    # Edge 101 has a crossing at x=50, so [30, 70] (40m / 100m -> ratio 0.4)
    # lies inside the 20m buffer. Edge 102 is far from the crossing -> 0m, ratio 0.0.
    assert len(result) == 2
    assert result.loc[0, "is_crossing"] == 1
    assert result.loc[0, "crossing_length_m"] == pytest.approx(40.0, rel=1e-2)
    assert result.loc[0, "crossing_ratio"] == pytest.approx(0.4, rel=1e-2)
    assert result.loc[1, "is_crossing"] == 0
    assert result.loc[1, "crossing_length_m"] == pytest.approx(0.0)
    assert result.loc[1, "crossing_ratio"] == pytest.approx(0.0)
