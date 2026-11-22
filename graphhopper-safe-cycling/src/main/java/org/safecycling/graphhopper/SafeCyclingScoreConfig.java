package org.safecycling.graphhopper;

import java.util.List;
import java.util.Map;

public record SafeCyclingScoreConfig(
        String version,
        List<String> featureOrder,
        List<String> laneTypeOrder,
        Map<String, SafeCyclingCoefficientModel> laneModels,
        Map<String, Double> overrides,
        Map<String, SafeCyclingTermScaling> termScaling,
        double clampMin,
        double clampMax,
        Double defaultScore
) {
}
