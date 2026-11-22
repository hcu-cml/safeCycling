package org.safecycling.graphhopper;

import java.util.LinkedHashMap;
import java.util.Map;

public record SafeCyclingEdgeAttributes(
        String highway,
        String bicycle,
        double maxspeed,
        double lanes,
        double width,
        double maxspeedScore,
        double laneScoreNormalized,
        boolean hasParking,
        boolean isCrossing,
        boolean independentLane,
        boolean separatedLane,
        boolean cycleLane,
        boolean safetyLane,
        boolean pushLane,
        boolean bannedLane,
        boolean sharedLane
) {
    public Map<String, Double> features() {
        Map<String, Double> features = new LinkedHashMap<>();
        features.put("maxspeed_score", maxspeedScore);
        features.put("lane_score_normalized", laneScoreNormalized);
        features.put("has_parking", hasParking ? 1.0 : 0.0);
        features.put("is_crossing", isCrossing ? 1.0 : 0.0);
        return features;
    }

    public Map<String, Boolean> laneFlags() {
        Map<String, Boolean> laneFlags = new LinkedHashMap<>();
        laneFlags.put("independent_lane", independentLane);
        laneFlags.put("separated_lane", separatedLane);
        laneFlags.put("cycle_lane", cycleLane);
        laneFlags.put("safety_lane", safetyLane);
        laneFlags.put("push_lane", pushLane);
        laneFlags.put("banned_lane", bannedLane);
        laneFlags.put("shared_lane", sharedLane);
        laneFlags.put("has_parking", hasParking);
        laneFlags.put("is_crossing", isCrossing);
        return laneFlags;
    }
}
