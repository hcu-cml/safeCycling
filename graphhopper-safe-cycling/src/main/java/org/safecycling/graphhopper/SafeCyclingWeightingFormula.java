package org.safecycling.graphhopper;

public final class SafeCyclingWeightingFormula {
    public static final double DEFAULT_PUSH_PENALTY_FACTOR = 1000.0;
    /**
     * Default slider position when a request does not specify x/y: the balanced corner (x=1, y=1).
     * Used consistently by the HTTP API, the weighting factory and the CLI.
     */
    public static final double DEFAULT_X = 1.0;
    public static final double DEFAULT_Y = 1.0;
    public static final double SLIDER_EPS = 1e-9;

    /**
     * Upper bound for how far {@code score + crossingScoreDelta} read back from the graph can fall below zero.
     * Both values are computed as clamped scores in [clampMin >= 0, clampMax] and stored separately in
     * 1e-6-step encoded values with Math.round, so the stored sum can be at most one step (1e-6) below the
     * non-negative crossing score; 2e-6 also absorbs floating-point noise.
     */
    static final double SCORE_ROUNDING_SLACK = 2e-6;

    /**
     * GraphHopper's default A* beeline (BeelineSimplification = DistancePlaneProjection) can overestimate the
     * haversine distance that edge lengths are measured with: by at most 0.21 % for any two points in
     * lat 47..55.5 / lon 5.5..15.5 and 0.78 % over the whole graph bounds incl. ferry nodes
     * (lat 47.2..60.5 / lon 5.8..25.3), both grid-verified. Scaling the lower bound by 0.99 keeps the
     * heuristic admissible for the Germany graph at negligible search cost.
     */
    static final double BEELINE_SAFETY_FACTOR = 0.99;

    private SafeCyclingWeightingFormula() {
    }

    public static double evaluate(double length, double score, double x, double y, boolean pushLane) {
        return evaluate(length, score, 0.0, 0.0, x, y, pushLane);
    }

    public static double evaluate(
            double length,
            double score,
            double crossingLengthMeters,
            double crossingScoreDelta,
            double x,
            double y,
            boolean pushLane
    ) {
        if (pushLane) {
            return length * DEFAULT_PUSH_PENALTY_FACTOR;
        }

        double normalizedScore = score;
        if (Double.isNaN(normalizedScore)) {
            normalizedScore = Double.POSITIVE_INFINITY;
        } else if (normalizedScore < 0.0) {
            normalizedScore = 0.0;
        }

        // Virtual edges at snapped start/end points inherit the parent edge's full crossing length, and the
        // stored value is rounded to 1 cm, so the crossing part can never be longer than the edge itself.
        double crossingLength = Double.isNaN(crossingLengthMeters)
                ? 0.0
                : Math.min(Math.max(0.0, crossingLengthMeters), Math.max(0.0, length));

        if (isFastestToBalancedSegment(x, y)) {
            return Math.max(0.0, length * (1.0 + y * normalizedScore)
                    + y * crossingLength * crossingScoreDelta);
        }

        if (isBalancedToSafestSegment(x, y)) {
            return Math.max(0.0, length * (x + normalizedScore)
                    + crossingLength * crossingScoreDelta);
        }

        return length;
    }

    /**
     * Admissible lower bound of {@code evaluate(...) / length} for every edge, used as the A* beeline factor.
     *
     * <p>With crossingLength clamped to [0, length], score >= 0 and score + delta >= -SLACK:
     * <ul>
     *   <li>x == 1: w = L + y*((L - Lc)*score + Lc*(score + delta)) >= L*(1 - y*SLACK)</li>
     *   <li>y == 1: w = L*x + (L - Lc)*score + Lc*(score + delta) >= L*(x - SLACK)</li>
     *   <li>push lanes: w = 1000*L >= L; any other (x, y): w = L</li>
     * </ul>
     * Every case bound is <= 1, so it also holds for push lanes and the fallback branch.
     */
    public static double minWeightPerDistance(double x, double y) {
        double bound;
        if (isFastestToBalancedSegment(x, y)) {
            bound = 1.0 - Math.max(0.0, y) * SCORE_ROUNDING_SLACK;
        } else if (isBalancedToSafestSegment(x, y)) {
            bound = x - SCORE_ROUNDING_SLACK;
        } else {
            bound = 1.0;
        }
        if (!(bound > 0.0)) {
            return 0.0;
        }
        return Math.min(1.0, bound) * BEELINE_SAFETY_FACTOR;
    }

    /** True when (x, y) lies on one of the two slider segments: x == 1 and y in [0, 1], or y == 1 and x in [0, 1]. */
    public static boolean isOnSliderSegments(double x, double y) {
        return Double.isFinite(x) && Double.isFinite(y)
                && (isFastestToBalancedSegment(x, y) || isBalancedToSafestSegment(x, y));
    }

    private static boolean isFastestToBalancedSegment(double x, double y) {
        return Math.abs(x - 1.0) < SLIDER_EPS && y >= -SLIDER_EPS && y <= 1.0 + SLIDER_EPS;
    }

    private static boolean isBalancedToSafestSegment(double x, double y) {
        return Math.abs(y - 1.0) < SLIDER_EPS && x >= -SLIDER_EPS && x <= 1.0 + SLIDER_EPS;
    }
}
