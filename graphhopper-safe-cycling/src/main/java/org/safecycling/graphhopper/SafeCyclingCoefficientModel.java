package org.safecycling.graphhopper;

import java.util.Map;

public record SafeCyclingCoefficientModel(
        double intercept,
        Map<String, Double> terms,
        Map<String, SafeCyclingTermScaling> termScaling
) {
}
