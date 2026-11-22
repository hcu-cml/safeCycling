package org.safecycling.graphhopper;

import com.graphhopper.routing.ev.BooleanEncodedValue;
import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.ev.EncodedValueLookup;
import com.graphhopper.routing.weighting.TurnCostProvider;
import com.graphhopper.routing.weighting.Weighting;
import com.graphhopper.util.EdgeIteratorState;

public final class SafeCyclingWeighting implements Weighting {
    public static final String NAME = "safe_cycling";
    private static final double CYCLING_SPEED_KMH = 16.0;
    private static final String BIKE_ACCESS = "bike_access";
    private static final String BIKE_AVERAGE_SPEED = "bike_average_speed";

    private final BooleanEncodedValue bikeAccessEnc;
    private final DecimalEncodedValue bikeAverageSpeedEnc;
    private final DecimalEncodedValue adjustedScoreEnc;
    private final DecimalEncodedValue crossingLengthEnc;
    private final DecimalEncodedValue crossingScoreDeltaEnc;
    private final BooleanEncodedValue pushLaneEnc;
    private final TurnCostProvider turnCostProvider;
    private final double x;
    private final double y;
    private final boolean distanceOnly;
    private final double minWeightPerDistance;

    public SafeCyclingWeighting(EncodedValueLookup lookup, double x, double y) {
        this(
                lookup.getDecimalEncodedValue(SafeCyclingEncodedValues.ADJUSTED_SCORE),
                lookup.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_LENGTH_M),
                lookup.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_SCORE_DELTA),
                lookup.getBooleanEncodedValue(SafeCyclingEncodedValues.PUSH_LANE),
                lookup.getBooleanEncodedValue(BIKE_ACCESS),
                lookup.getDecimalEncodedValue(BIKE_AVERAGE_SPEED),
                TurnCostProvider.NO_TURN_COST_PROVIDER,
                x,
                y
        );
    }

    public SafeCyclingWeighting(
            DecimalEncodedValue adjustedScoreEnc,
            DecimalEncodedValue crossingLengthEnc,
            DecimalEncodedValue crossingScoreDeltaEnc,
            BooleanEncodedValue pushLaneEnc,
            BooleanEncodedValue bikeAccessEnc,
            DecimalEncodedValue bikeAverageSpeedEnc,
            TurnCostProvider turnCostProvider,
            double x,
            double y
    ) {
        this.bikeAccessEnc = bikeAccessEnc;
        this.bikeAverageSpeedEnc = bikeAverageSpeedEnc;
        this.adjustedScoreEnc = adjustedScoreEnc;
        this.crossingLengthEnc = crossingLengthEnc;
        this.crossingScoreDeltaEnc = crossingScoreDeltaEnc;
        this.pushLaneEnc = pushLaneEnc;
        this.turnCostProvider = turnCostProvider;
        this.x = x;
        this.y = y;
        this.distanceOnly = x == 1.0 && y == 0.0;
        this.minWeightPerDistance = SafeCyclingWeightingFormula.minWeightPerDistance(x, y);
    }

    /**
     * Admissible A* beeline factor: every edge satisfies weight >= this * edge distance (see
     * {@link SafeCyclingWeightingFormula#minWeightPerDistance(double, double)}).
     */
    @Override
    public double calcMinWeightPerDistance() {
        return minWeightPerDistance;
    }

    @Override
    public double calcEdgeWeight(EdgeIteratorState edgeState, boolean reverse) {
        if (!hasBikeAccess(edgeState, reverse)) {
            return Double.POSITIVE_INFINITY;
        }

        double bikeSpeed = reverse ? edgeState.getReverse(bikeAverageSpeedEnc) : edgeState.get(bikeAverageSpeedEnc);
        if (bikeSpeed <= 0.0) {
            return Double.POSITIVE_INFINITY;
        }

        double distance = edgeState.getDistance();
        boolean pushLane = reverse ? edgeState.getReverse(pushLaneEnc) : edgeState.get(pushLaneEnc);
        if (pushLane) {
            return distance * SafeCyclingWeightingFormula.DEFAULT_PUSH_PENALTY_FACTOR;
        }
        if (distanceOnly) {
            return distance;
        }

        double score = reverse ? edgeState.getReverse(adjustedScoreEnc) : edgeState.get(adjustedScoreEnc);
        double crossingLength = reverse ? edgeState.getReverse(crossingLengthEnc) : edgeState.get(crossingLengthEnc);
        // A zero-length crossing contributes no weight. Its encoded score delta is always finite.
        double crossingScoreDelta = crossingLength > 0.0
                ? (reverse ? edgeState.getReverse(crossingScoreDeltaEnc) : edgeState.get(crossingScoreDeltaEnc))
                : 0.0;
        return SafeCyclingWeightingFormula.evaluate(
                distance,
                score,
                crossingLength,
                crossingScoreDelta,
                x,
                y,
                false
        );
    }

    @Override
    public long calcEdgeMillis(EdgeIteratorState edgeState, boolean reverse) {
        if (!hasBikeAccess(edgeState, reverse)) {
            return Long.MAX_VALUE;
        }

        double bikeSpeed = reverse ? edgeState.getReverse(bikeAverageSpeedEnc) : edgeState.get(bikeAverageSpeedEnc);
        if (bikeSpeed <= 0.0) {
            return Long.MAX_VALUE;
        }
        double metersPerSecond = CYCLING_SPEED_KMH * 1000.0 / 3600.0;
        return Math.round(edgeState.getDistance() / metersPerSecond * 1000.0);
    }

    private boolean hasBikeAccess(EdgeIteratorState edgeState, boolean reverse) {
        return reverse ? edgeState.getReverse(bikeAccessEnc) : edgeState.get(bikeAccessEnc);
    }

    @Override
    public double calcTurnWeight(int inEdge, int viaNode, int outEdge) {
        return turnCostProvider.calcTurnWeight(inEdge, viaNode, outEdge);
    }

    @Override
    public long calcTurnMillis(int inEdge, int viaNode, int outEdge) {
        return turnCostProvider.calcTurnMillis(inEdge, viaNode, outEdge);
    }

    @Override
    public boolean hasTurnCosts() {
        return turnCostProvider != TurnCostProvider.NO_TURN_COST_PROVIDER;
    }

    @Override
    public String getName() {
        return NAME;
    }

    double x() {
        return x;
    }

    double y() {
        return y;
    }
}
