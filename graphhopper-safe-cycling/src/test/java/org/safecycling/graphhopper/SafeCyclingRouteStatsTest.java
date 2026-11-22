package org.safecycling.graphhopper;

import com.graphhopper.util.details.PathDetail;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SafeCyclingRouteStatsTest {
    @Test
    void aggregatesBaseScoreWithoutCrossing() {
        SafeCyclingRouteStats stats = SafeCyclingRouteStats.fromPathDetails(Map.of(
                SafeCyclingRouteStats.DISTANCE, List.of(detail(0, 1, 100.0)),
                SafeCyclingEncodedValues.ADJUSTED_SCORE, List.of(detail(0, 1, 0.3))
        ), 100.0);

        assertEquals(100.0, stats.totalLengthMeters(), 1e-9);
        assertEquals(1, stats.segmentCount());
        assertEquals(0.3, stats.sumAdjustedScore(), 1e-9);
        assertEquals(30.0, stats.exposureLengthWeighted(), 1e-9);
        assertEquals(0.3, stats.meanScorePerMeter(), 1e-9);
        assertEquals(1.0, stats.safeDistanceShare(), 1e-9);
    }

    @Test
    void appliesCrossingScoreOnlyToCrossingLength() {
        SafeCyclingRouteStats stats = SafeCyclingRouteStats.fromPathDetails(Map.of(
                SafeCyclingRouteStats.DISTANCE, List.of(detail(0, 1, 100.0)),
                SafeCyclingEncodedValues.ADJUSTED_SCORE, List.of(detail(0, 1, 0.3)),
                SafeCyclingEncodedValues.CROSSING_LENGTH_M, List.of(detail(0, 1, 20.0)),
                SafeCyclingEncodedValues.CROSSING_SCORE, List.of(detail(0, 1, 0.8)),
                SafeCyclingEncodedValues.CROSSING_SCORE_DELTA, List.of(detail(0, 1, 0.5))
        ), 100.0);

        assertEquals(40.0, stats.exposureLengthWeighted(), 1e-9);
        assertEquals(0.4, stats.meanScorePerMeter(), 1e-9);
        assertEquals(0.8, stats.safeDistanceShare(), 1e-9);
    }

    @Test
    void preservesNegativeCrossingDelta() {
        SafeCyclingRouteStats stats = SafeCyclingRouteStats.fromPathDetails(Map.of(
                SafeCyclingRouteStats.DISTANCE, List.of(detail(0, 1, 100.0)),
                SafeCyclingEncodedValues.ADJUSTED_SCORE, List.of(detail(0, 1, 0.7)),
                SafeCyclingEncodedValues.CROSSING_LENGTH_M, List.of(detail(0, 1, 40.0)),
                SafeCyclingEncodedValues.CROSSING_SCORE, List.of(detail(0, 1, 0.2)),
                SafeCyclingEncodedValues.CROSSING_SCORE_DELTA, List.of(detail(0, 1, -0.5))
        ), 100.0);

        assertEquals(50.0, stats.exposureLengthWeighted(), 1e-9);
        assertEquals(0.5, stats.meanScorePerMeter(), 1e-9);
        assertEquals(0.4, stats.safeDistanceShare(), 1e-9);
    }

    @Test
    void capsCrossingLengthToTraversedDistance() {
        SafeCyclingRouteStats stats = SafeCyclingRouteStats.fromPathDetails(Map.of(
                SafeCyclingRouteStats.DISTANCE, List.of(detail(0, 1, 10.0)),
                SafeCyclingEncodedValues.ADJUSTED_SCORE, List.of(detail(0, 1, 0.3)),
                SafeCyclingEncodedValues.CROSSING_LENGTH_M, List.of(detail(0, 1, 40.0)),
                SafeCyclingEncodedValues.CROSSING_SCORE, List.of(detail(0, 1, 0.8))
        ), 10.0);

        assertEquals(8.0, stats.exposureLengthWeighted(), 1e-9);
        assertEquals(0.8, stats.meanScorePerMeter(), 1e-9);
        assertEquals(0.0, stats.safeDistanceShare(), 1e-9);
    }

    @Test
    void usesActiveValueForMergedScoreIntervals() {
        SafeCyclingRouteStats stats = SafeCyclingRouteStats.fromPathDetails(Map.of(
                SafeCyclingRouteStats.DISTANCE, List.of(
                        detail(0, 1, 10.0),
                        detail(1, 2, 20.0)
                ),
                SafeCyclingEncodedValues.ADJUSTED_SCORE, List.of(detail(0, 2, 0.25))
        ), 30.0);

        assertEquals(30.0, stats.totalLengthMeters(), 1e-9);
        assertEquals(2, stats.segmentCount());
        assertEquals(0.5, stats.sumAdjustedScore(), 1e-9);
        assertEquals(7.5, stats.exposureLengthWeighted(), 1e-9);
        assertEquals(1.0, stats.safeDistanceShare(), 1e-9);
    }

    private PathDetail detail(int first, int last, Object value) {
        PathDetail detail = new PathDetail(value);
        detail.setFirst(first);
        detail.setLast(last);
        return detail;
    }
}
