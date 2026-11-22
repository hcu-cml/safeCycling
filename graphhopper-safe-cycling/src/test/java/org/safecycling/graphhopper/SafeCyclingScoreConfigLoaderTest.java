package org.safecycling.graphhopper;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeCyclingScoreConfigLoaderTest {
    private static final Path COEFFICIENT_CONFIG = Path.of(
            "..",
            "config",
            "graphhopper",
            "safe_cycling_coefficients.json"
    );

    @Test
    void loadsExportedCoefficientConfig() throws Exception {
        SafeCyclingScoreConfig config = SafeCyclingScoreConfigLoader.load(COEFFICIENT_CONFIG);

        assertEquals("pooled-lane-ols-36f696cff860", config.version());
        assertEquals(4, config.laneModels().size());
        assertEquals(4, config.laneModels().get("cycle_lane").terms().size());
        assertTrue(config.laneModels().get("cycle_lane").termScaling().isEmpty());
    }

    @Test
    void scoresMatchPythonExportedReferenceValues() throws Exception {
        SafeCyclingScoreConfig config = SafeCyclingScoreConfigLoader.load(COEFFICIENT_CONFIG);
        SafeCyclingScoreCalculator calculator = new SafeCyclingScoreCalculator(config);
        Map<String, Double> features = Map.of(
                "maxspeed_score", 0.5,
                "lane_score_normalized", 0.4,
                "has_parking", 1.0,
                "is_crossing", 0.0
        );

        assertEquals(
                0.6390266107034797,
                calculator.scoreEdge(features, Map.of("cycle_lane", true)),
                1e-12
        );
        assertEquals(
                0.45345722955307366,
                calculator.scoreEdge(features, Map.of("safety_lane", true)),
                1e-12
        );
        assertEquals(
                0.4422711990466812,
                calculator.scoreEdge(features, Map.of("separated_lane", true)),
                1e-12
        );
        assertEquals(
                0.7920422076395046,
                calculator.scoreEdge(features, Map.of("shared_lane", true)),
                1e-12
        );
    }

    @Test
    void appliesScoreOverridesAfterRegression() throws Exception {
        SafeCyclingScoreConfig config = SafeCyclingScoreConfigLoader.load(COEFFICIENT_CONFIG);
        SafeCyclingScoreCalculator calculator = new SafeCyclingScoreCalculator(config);
        Map<String, Double> features = Map.of(
                "maxspeed_score", 0.5,
                "lane_score_normalized", 0.4,
                "has_parking", 1.0,
                "is_crossing", 0.0
        );

        assertEquals(
                0.0,
                calculator.scoreEdge(features, Map.of("cycle_lane", true, "independent_lane", true)),
                0.0
        );
        assertEquals(
                1.0,
                calculator.scoreEdge(features, Map.of("cycle_lane", true, "banned_lane", true)),
                0.0
        );
    }
}
