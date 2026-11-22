package org.safecycling.graphhopper;

import java.util.List;

public final class SafeCyclingEncodedValues {
    public static final String ADJUSTED_SCORE = "safe_cycling_adjusted_score";
    public static final String INDEPENDENT_LANE = "safe_cycling_independent_lane";
    public static final String SEPARATED_LANE = "safe_cycling_separated_lane";
    public static final String CYCLE_LANE = "safe_cycling_cycle_lane";
    public static final String SAFETY_LANE = "safe_cycling_safety_lane";
    public static final String PUSH_LANE = "safe_cycling_push_lane";
    public static final String BANNED_LANE = "safe_cycling_banned_lane";
    public static final String SHARED_LANE = "safe_cycling_shared_lane";
    public static final String HAS_PARKING = "safe_cycling_has_parking";
    public static final String IS_CROSSING = "safe_cycling_is_crossing";
    public static final String MAXSPEED_SCORE = "safe_cycling_maxspeed_score";
    public static final String LANE_SCORE_NORMALIZED = "safe_cycling_lane_score_normalized";
    public static final String CROSSING_LENGTH_M = "safe_cycling_crossing_length_m";
    public static final String CROSSING_SCORE = "safe_cycling_crossing_score";
    public static final String CROSSING_SCORE_DELTA = "safe_cycling_crossing_score_delta";
    public static final String CROSSING_NODE_COUNT = "safe_cycling_crossing_node_count";

    public static final List<String> LANE_FLAGS = List.of(
            INDEPENDENT_LANE,
            SEPARATED_LANE,
            CYCLE_LANE,
            SAFETY_LANE,
            PUSH_LANE,
            BANNED_LANE,
            SHARED_LANE
    );

    private SafeCyclingEncodedValues() {
    }
}
