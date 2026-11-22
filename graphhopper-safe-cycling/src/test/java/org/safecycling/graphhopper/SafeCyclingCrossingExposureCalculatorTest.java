package org.safecycling.graphhopper;

import com.graphhopper.reader.ReaderWay;
import com.graphhopper.util.PointList;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SafeCyclingCrossingExposureCalculatorTest {
    private static final double EARTH_RADIUS_METERS = 6_371_000.0;
    private final SafeCyclingCrossingExposureCalculator calculator = new SafeCyclingCrossingExposureCalculator();

    @Test
    void crossingInMiddleOfStraightHundredMeterEdgeGivesFortyMetersExposure() {
        ReaderWay way = way(
                pointList(0.0, 50.0, 100.0),
                List.of(Map.of(), Map.of("highway", "crossing"), Map.of()),
                100.0
        );

        CrossingExposure exposure = calculator.calculate(way);

        assertEquals(40.0, exposure.lengthMeters(), 0.1);
        assertEquals(1, exposure.nodeCount());
    }

    @Test
    void crossingNearEndpointClipsExposureAtEdgeStart() {
        ReaderWay way = way(
                pointList(0.0, 10.0, 100.0),
                List.of(Map.of(), Map.of("footway", "crossing"), Map.of()),
                100.0
        );

        CrossingExposure exposure = calculator.calculate(way);

        assertEquals(30.0, exposure.lengthMeters(), 0.1);
        assertEquals(1, exposure.nodeCount());
    }

    @Test
    void overlappingCrossingBuffersAreMerged() {
        ReaderWay way = way(
                pointList(0.0, 45.0, 55.0, 100.0),
                List.of(
                        Map.of(),
                        Map.of("crossing:markings", "yes"),
                        Map.of("crossing:signals", "yes"),
                        Map.of()
                ),
                100.0
        );

        CrossingExposure exposure = calculator.calculate(way);

        assertEquals(50.0, exposure.lengthMeters(), 0.1);
        assertEquals(2, exposure.nodeCount());
    }

    @Test
    void edgeWithNoCrossingNodeHasNoExposure() {
        ReaderWay way = way(
                pointList(0.0, 50.0, 100.0),
                List.of(Map.of(), Map.of("highway", "traffic_signals"), Map.of()),
                100.0
        );

        CrossingExposure exposure = calculator.calculate(way);

        assertEquals(0.0, exposure.lengthMeters(), 0.0);
        assertEquals(0, exposure.nodeCount());
    }

    @Test
    void recognizesRailwayCrossingNodes() {
        ReaderWay way = way(
                pointList(0.0, 50.0, 100.0),
                List.of(Map.of(), Map.of("railway", "level_crossing"), Map.of()),
                100.0
        );

        CrossingExposure exposure = calculator.calculate(way);

        assertEquals(40.0, exposure.lengthMeters(), 0.1);
        assertEquals(1, exposure.nodeCount());
    }

    private ReaderWay way(PointList pointList, List<Map<String, Object>> nodeTags, double edgeDistance) {
        ReaderWay way = new ReaderWay(1);
        way.setTag(SafeCyclingCrossingExposureCalculator.POINT_LIST, pointList);
        way.setTag(SafeCyclingCrossingExposureCalculator.NODE_TAGS, nodeTags);
        way.setTag(SafeCyclingCrossingExposureCalculator.EDGE_DISTANCE, edgeDistance);
        return way;
    }

    private PointList pointList(double... distancesMeters) {
        PointList pointList = new PointList(distancesMeters.length, false);
        for (double distance : distancesMeters) {
            pointList.add(0.0, lonForMeters(distance));
        }
        return pointList;
    }

    private double lonForMeters(double distance) {
        return Math.toDegrees(distance / EARTH_RADIUS_METERS);
    }
}
