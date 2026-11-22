package org.safecycling.graphhopper;

import com.graphhopper.routing.ev.ArrayEdgeIntAccess;
import com.graphhopper.routing.ev.BooleanEncodedValue;
import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.ev.DecimalEncodedValueImpl;
import com.graphhopper.routing.ev.EdgeIntAccess;
import com.graphhopper.routing.ev.SimpleBooleanEncodedValue;
import com.graphhopper.routing.util.EncodingManager;
import com.graphhopper.util.EdgeIteratorState;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeCyclingWeightingTest {
    private final DecimalEncodedValue scoreEnc = new DecimalEncodedValueImpl(
            SafeCyclingEncodedValues.ADJUSTED_SCORE,
            20,
            0.000001,
            false
    );
    private final DecimalEncodedValue crossingLengthEnc = new DecimalEncodedValueImpl(
            SafeCyclingEncodedValues.CROSSING_LENGTH_M,
            24,
            0.01,
            false
    );
    private final DecimalEncodedValue crossingScoreDeltaEnc = new DecimalEncodedValueImpl(
            SafeCyclingEncodedValues.CROSSING_SCORE_DELTA,
            21,
            -1.0,
            0.000001,
            false,
            false,
            false
    );
    private final BooleanEncodedValue pushLaneEnc = new SimpleBooleanEncodedValue(
            SafeCyclingEncodedValues.PUSH_LANE
    );
    private final BooleanEncodedValue bikeAccessEnc = new SimpleBooleanEncodedValue(
            "bike_access",
            true
    );
    private final DecimalEncodedValue bikeAverageSpeedEnc = new DecimalEncodedValueImpl(
            "bike_average_speed",
            5,
            0.5,
            true
    );

    @Test
    void matchesFastestBalancedSafestSliderRegions() {
        EdgeIteratorState edge = edge(100.0, 0.4, 40.0, 0.2, false);

        assertEquals(100.0, weighting(1.0, 0.0).calcEdgeWeight(edge, false));
        assertEquals(148.0, weighting(1.0, 1.0).calcEdgeWeight(edge, false));
        assertEquals(48.0, weighting(0.0, 1.0).calcEdgeWeight(edge, false));
    }

    @Test
    void preservesNegativeCrossingScoreDelta() {
        EdgeIteratorState edge = edge(100.0, 0.4, 40.0, -0.1, false);

        assertEquals(36.0, weighting(0.0, 1.0).calcEdgeWeight(edge, false));
    }

    @Test
    void appliesFinitePushLanePenalty() {
        EdgeIteratorState edge = edge(12.0, 0.0, 12.0, 1.0, true);

        assertEquals(12000.0, weighting(0.0, 1.0).calcEdgeWeight(edge, false));
    }

    @Test
    void usesDistanceBasedCyclingTime() {
        EdgeIteratorState edge = edge(16000.0, 0.0, 0.0, 0.0, false);

        assertEquals(3_600_000L, weighting(1.0, 0.0).calcEdgeMillis(edge, false));
    }

    @Test
    void clampsCrossingLengthToEdgeDistance() {
        // A virtual edge at a snapped start point: 10 m long, but it inherits the parent's 40 m crossing.
        EdgeIteratorState virtualEdge = edge(10.0, 0.4, 40.0, 0.2, false);
        EdgeIteratorState fullCrossing = edge(10.0, 0.4, 10.0, 0.2, false);

        assertEquals(10.0 * (1.0 + 0.4) + 10.0 * 0.2, weighting(1.0, 1.0).calcEdgeWeight(virtualEdge, false), 1e-9);
        assertEquals(
                weighting(0.0, 1.0).calcEdgeWeight(fullCrossing, false),
                weighting(0.0, 1.0).calcEdgeWeight(virtualEdge, false),
                1e-12
        );
        assertEquals(36.0, SafeCyclingWeightingFormula.evaluate(100.0, 0.4, 400.0, -0.04, 0.0, 1.0, false), 1e-9);
    }

    @Test
    void negativeCrossingDeltaCannotPushVirtualEdgeBelowBound() {
        // Without the clamp, 10 m * 0.0 + 40 m * -0.4 would be negative and break the A* lower bound.
        EdgeIteratorState virtualEdge = edge(10.0, 0.4, 40.0, -0.4, false);
        SafeCyclingWeighting safest = weighting(0.005, 1.0);

        double weight = safest.calcEdgeWeight(virtualEdge, false);

        assertEquals(10.0 * 0.005, weight, 1e-9);
        assertTrue(weight >= safest.calcMinWeightPerDistance() * 10.0);
    }

    @Test
    void minWeightPerDistanceMatchesSliderSegments() {
        double factor = SafeCyclingWeightingFormula.BEELINE_SAFETY_FACTOR;
        double slack = SafeCyclingWeightingFormula.SCORE_ROUNDING_SLACK;

        assertEquals(factor, weighting(1.0, 0.0).calcMinWeightPerDistance(), 1e-15);
        assertEquals((1.0 - slack) * factor, weighting(1.0, 1.0).calcMinWeightPerDistance(), 1e-15);
        assertEquals((1.0 - 0.5 * slack) * factor, weighting(1.0, 0.5).calcMinWeightPerDistance(), 1e-15);
        assertEquals((0.5 - slack) * factor, weighting(0.5, 1.0).calcMinWeightPerDistance(), 1e-15);
        assertEquals((0.005 - slack) * factor, weighting(0.005, 1.0).calcMinWeightPerDistance(), 1e-15);
        assertEquals(0.0, weighting(0.0, 1.0).calcMinWeightPerDistance(), 0.0);
        // Off-segment parameters fall back to plain length.
        assertEquals(factor, weighting(0.5, 0.5).calcMinWeightPerDistance(), 1e-15);
        assertTrue(weighting(1.0, 1.0).calcMinWeightPerDistance() > 0.98);
    }

    @Test
    void heuristicLowerBoundHoldsForEdgeCasesAndRandomStoredValues() {
        EncodingManager encodingManager = storedValueEncodingManager();
        DecimalEncodedValue storedScore = encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.ADJUSTED_SCORE);
        DecimalEncodedValue storedDelta = encodingManager.getDecimalEncodedValue(
                SafeCyclingEncodedValues.CROSSING_SCORE_DELTA);
        DecimalEncodedValue storedCrossingLength = encodingManager.getDecimalEncodedValue(
                SafeCyclingEncodedValues.CROSSING_LENGTH_M);
        EdgeIntAccess access = ArrayEdgeIntAccess.createFromBytes(encodingManager.getBytesForFlags());

        double[][] sliders = {
                {1.0, 0.0}, {1.0, 1e-9}, {1.0, 0.25}, {1.0, 0.5}, {1.0, 0.999999}, {1.0, 1.0},
                {1.0 - 5e-10, 1.0 + 5e-10}, {0.999, 1.0}, {0.5, 1.0}, {0.1, 1.0}, {0.005, 1.0},
                {1e-6, 1.0}, {0.0, 1.0}, {0.0, 0.0}, {0.5, 0.5}, {0.3, 0.7}
        };
        double[] scores = {0.0, 1e-7, 4.999e-7, 5e-7, 5.001e-7, 1.5e-6, 0.123456789, 0.5, 0.9999995, 1.0};
        double[] distances = {0.0, 1e-3, 0.5, 1.0, 12.3456, 100.0, 5000.0};
        double[] crossingFactors = {0.0, 0.3, 1.0, 1.7, 4.0};
        Random random = new Random(20261119L);

        int checked = 0;
        for (double[] slider : sliders) {
            SafeCyclingWeighting weighting = weighting(storedScore, storedDelta, storedCrossingLength, slider[0], slider[1]);
            double bound = weighting.calcMinWeightPerDistance();
            assertTrue(bound >= 0.0 && bound <= 1.0, "bound out of range: " + bound);
            for (double base : scores) {
                for (double crossing : scores) {
                    for (double distance : distances) {
                        for (double crossingFactor : crossingFactors) {
                            for (boolean pushLane : new boolean[]{false, true}) {
                                checked += assertBound(weighting, bound, access, storedScore, storedDelta,
                                        storedCrossingLength, distance, base, crossing, crossingFactor * distance,
                                        pushLane);
                            }
                        }
                    }
                }
            }
            for (int i = 0; i < 20_000; i++) {
                double base = random.nextDouble();
                // Crossing scores at the clamp minimum are the worst case for negative deltas.
                double crossing = random.nextInt(4) == 0 ? 0.0 : random.nextDouble();
                double distance = random.nextDouble() * Math.pow(10.0, random.nextInt(5));
                double crossingLength = Math.min(1000.0, random.nextDouble() * 3.0 * distance);
                checked += assertBound(weighting, bound, access, storedScore, storedDelta, storedCrossingLength,
                        distance, base, crossing, crossingLength, random.nextInt(20) == 0);
            }
        }
        assertTrue(checked > 300_000);
    }

    private int assertBound(
            SafeCyclingWeighting weighting,
            double bound,
            EdgeIntAccess access,
            DecimalEncodedValue storedScore,
            DecimalEncodedValue storedDelta,
            DecimalEncodedValue storedCrossingLength,
            double distance,
            double baseScore,
            double crossingScore,
            double crossingLength,
            boolean pushLane
    ) {
        // Round-trip through the real encoded values, exactly as SafeCyclingTagParser stores them.
        storedScore.setDecimal(false, 0, access, baseScore);
        storedDelta.setDecimal(false, 0, access, crossingScore - baseScore);
        storedCrossingLength.setDecimal(false, 0, access, crossingLength);
        double score = storedScore.getDecimal(false, 0, access);
        double delta = storedDelta.getDecimal(false, 0, access);
        double length = storedCrossingLength.getDecimal(false, 0, access);

        double weight = weighting.calcEdgeWeight(edge(distance, score, length, delta, pushLane), false);
        assertTrue(
                weight >= bound * distance,
                () -> String.format(
                        java.util.Locale.ROOT,
                        "weight %.17g < bound %.17g * distance %.17g (x=%s y=%s score=%s delta=%s crossing=%s push=%s)",
                        weight, bound, distance, weighting.x(), weighting.y(), score, delta, length, pushLane
                )
        );
        return 1;
    }

    private EncodingManager storedValueEncodingManager() {
        SafeCyclingImportRegistry registry = new SafeCyclingImportRegistry(
                new com.graphhopper.routing.ev.DefaultImportRegistry(),
                java.nio.file.Path.of("..", "config", "graphhopper", "safe_cycling_coefficients.json")
        );
        com.graphhopper.util.PMap properties = new com.graphhopper.util.PMap();
        EncodingManager.Builder builder = EncodingManager.start();
        for (String name : new String[]{
                SafeCyclingEncodedValues.ADJUSTED_SCORE,
                SafeCyclingEncodedValues.CROSSING_SCORE_DELTA,
                SafeCyclingEncodedValues.CROSSING_LENGTH_M
        }) {
            builder.add(registry.createImportUnit(name).getCreateEncodedValue().apply(properties));
        }
        return builder.build();
    }

    private SafeCyclingWeighting weighting(
            DecimalEncodedValue score,
            DecimalEncodedValue delta,
            DecimalEncodedValue crossingLength,
            double x,
            double y
    ) {
        return new SafeCyclingWeighting(
                score,
                crossingLength,
                delta,
                pushLaneEnc,
                bikeAccessEnc,
                bikeAverageSpeedEnc,
                com.graphhopper.routing.weighting.TurnCostProvider.NO_TURN_COST_PROVIDER,
                x,
                y
        );
    }

    private SafeCyclingWeighting weighting(double x, double y) {
        return new SafeCyclingWeighting(
                scoreEnc,
                crossingLengthEnc,
                crossingScoreDeltaEnc,
                pushLaneEnc,
                bikeAccessEnc,
                bikeAverageSpeedEnc,
                com.graphhopper.routing.weighting.TurnCostProvider.NO_TURN_COST_PROVIDER,
                x,
                y
        );
    }

    @Test
    void rejectsInaccessibleBikeDirections() {
        EdgeIteratorState edge = edge(100.0, 0.4, 0.0, 0.0, false, 12.0, false);

        assertEquals(Double.POSITIVE_INFINITY, weighting(0.0, 1.0).calcEdgeWeight(edge, false));
        assertEquals(Long.MAX_VALUE, weighting(0.0, 1.0).calcEdgeMillis(edge, false));
    }

    @Test
    void rejectsZeroSpeedEvenWhenBikeAccessIsAllowed() {
        EdgeIteratorState edge = edge(100.0, 0.4, 0.0, 0.0, false, 0.0, true);

        assertEquals(Double.POSITIVE_INFINITY, weighting(0.0, 1.0).calcEdgeWeight(edge, false));
        assertEquals(Long.MAX_VALUE, weighting(0.0, 1.0).calcEdgeMillis(edge, false));
    }

    private EdgeIteratorState edge(
            double distance,
            double score,
            double crossingLengthMeters,
            double crossingScoreDelta,
            boolean pushLane
    ) {
        return edge(distance, score, crossingLengthMeters, crossingScoreDelta, pushLane, 12.0, true);
    }

    private EdgeIteratorState edge(
            double distance,
            double score,
            double crossingLengthMeters,
            double crossingScoreDelta,
            boolean pushLane,
            double bikeSpeed,
            boolean bikeAccess
    ) {
        return (EdgeIteratorState) Proxy.newProxyInstance(
                EdgeIteratorState.class.getClassLoader(),
                new Class[]{EdgeIteratorState.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getDistance" -> distance;
                    case "get", "getReverse" -> {
                        if (args[0] instanceof DecimalEncodedValue decimalEncodedValue) {
                            yield switch (decimalEncodedValue.getName()) {
                                case SafeCyclingEncodedValues.ADJUSTED_SCORE -> score;
                                case SafeCyclingEncodedValues.CROSSING_LENGTH_M -> crossingLengthMeters;
                                case SafeCyclingEncodedValues.CROSSING_SCORE_DELTA -> crossingScoreDelta;
                                case "bike_average_speed" -> bikeSpeed;
                                default -> 0.0;
                            };
                        }
                        if (args[0] instanceof BooleanEncodedValue booleanEncodedValue) {
                            yield switch (booleanEncodedValue.getName()) {
                                case SafeCyclingEncodedValues.PUSH_LANE -> pushLane;
                                case "bike_access" -> bikeAccess;
                                default -> false;
                            };
                        }
                        yield null;
                    }
                    case "toString" -> "edge";
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private Object defaultValue(Class<?> returnType) {
        if (returnType.equals(boolean.class)) {
            return false;
        }
        if (returnType.equals(int.class)) {
            return 0;
        }
        if (returnType.equals(long.class)) {
            return 0L;
        }
        if (returnType.equals(double.class)) {
            return 0.0;
        }
        return null;
    }
}
