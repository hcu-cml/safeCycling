package org.safecycling.graphhopper;

import com.graphhopper.reader.ReaderWay;
import com.graphhopper.routing.ev.ArrayEdgeIntAccess;
import com.graphhopper.routing.ev.DecimalEncodedValueImpl;
import com.graphhopper.routing.ev.DefaultImportRegistry;
import com.graphhopper.routing.ev.EdgeIntAccess;
import com.graphhopper.routing.ev.IntEncodedValueImpl;
import com.graphhopper.routing.ev.SimpleBooleanEncodedValue;
import com.graphhopper.routing.util.EncodingManager;
import com.graphhopper.storage.IntsRef;
import com.graphhopper.util.PointList;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeCyclingTagParserTest {
    private static final Path COEFFICIENT_CONFIG = Path.of(
            "..",
            "config",
            "graphhopper",
            "safe_cycling_coefficients.json"
    );

    @Test
    void storesSafeCyclingEncodedValuesFromWayTags() throws Exception {
        EncodingManager encodingManager = encodingManager();
        SafeCyclingScoreConfig scoreConfig = SafeCyclingScoreConfigLoader.load(COEFFICIENT_CONFIG);
        SafeCyclingTagParser parser = new SafeCyclingTagParser(encodingManager, scoreConfig);
        EdgeIntAccess edgeIntAccess = ArrayEdgeIntAccess.createFromBytes(encodingManager.getBytesForFlags());
        ReaderWay way = new ReaderWay(123);
        way.setTags(Map.of(
                "highway", "residential",
                "maxspeed", "50",
                "lanes", "3",
                "parking:right", "street_side",
                "cycleway:right", "lane",
                "cycleway:right:lane", "advisory"
        ));
        way.setTag(SafeCyclingCrossingExposureCalculator.POINT_LIST, pointList(0.0, 50.0, 100.0));
        way.setTag(SafeCyclingCrossingExposureCalculator.NODE_TAGS, List.of(
                Map.of(),
                Map.of("highway", "crossing"),
                Map.of()
        ));
        way.setTag(SafeCyclingCrossingExposureCalculator.EDGE_DISTANCE, 100.0);

        parser.handleWayTags(0, edgeIntAccess, way, IntsRef.EMPTY);

        assertEquals(
                0.46063182670163516,
                encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.ADJUSTED_SCORE)
                        .getDecimal(false, 0, edgeIntAccess),
                1e-6
        );
        assertEquals(
                40.0,
                encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_LENGTH_M)
                        .getDecimal(false, 0, edgeIntAccess),
                0.1
        );
        assertEquals(
                0.5496964104100727,
                encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_SCORE)
                        .getDecimal(false, 0, edgeIntAccess),
                1e-6
        );
        assertEquals(
                0.0890645837084375,
                encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_SCORE_DELTA)
                        .getDecimal(false, 0, edgeIntAccess),
                1e-6
        );
        assertEquals(
                1,
                encodingManager.getIntEncodedValue(SafeCyclingEncodedValues.CROSSING_NODE_COUNT)
                        .getInt(false, 0, edgeIntAccess)
        );
        assertEquals(
                0.5,
                encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.MAXSPEED_SCORE)
                        .getDecimal(false, 0, edgeIntAccess),
                1e-12
        );
        assertEquals(
                0.375,
                encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED)
                        .getDecimal(false, 0, edgeIntAccess),
                1e-12
        );
        assertTrue(encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.CYCLE_LANE)
                .getBool(false, 0, edgeIntAccess));
        assertTrue(encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.SAFETY_LANE)
                .getBool(false, 0, edgeIntAccess));
        assertTrue(encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.HAS_PARKING)
                .getBool(false, 0, edgeIntAccess));
        assertTrue(encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.IS_CROSSING)
                .getBool(false, 0, edgeIntAccess));
        assertEquals(
                0.7798444448836674,
                encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.ADJUSTED_SCORE)
                        .getDecimal(true, 0, edgeIntAccess),
                1e-6
        );
        assertTrue(encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.SHARED_LANE)
                .getBool(true, 0, edgeIntAccess));
        assertFalse(encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.CYCLE_LANE)
                .getBool(true, 0, edgeIntAccess));
    }

    @Test
    void keepsLongEdgeBaseScoreAndStoresOnlyLocalCrossingExposure() throws Exception {
        EncodingManager encodingManager = encodingManager();
        SafeCyclingScoreConfig scoreConfig = SafeCyclingScoreConfigLoader.load(COEFFICIENT_CONFIG);
        SafeCyclingTagParser parser = new SafeCyclingTagParser(encodingManager, scoreConfig);
        EdgeIntAccess edgeIntAccess = ArrayEdgeIntAccess.createFromBytes(encodingManager.getBytesForFlags());
        ReaderWay way = new ReaderWay(124);
        way.setTags(Map.of(
                "highway", "residential",
                "maxspeed", "50",
                "lanes", "3",
                "parking:right", "street_side",
                "cycleway:right", "lane",
                "cycleway:right:lane", "advisory"
        ));
        way.setTag(SafeCyclingCrossingExposureCalculator.POINT_LIST, pointList(0.0, 500.0, 1000.0));
        way.setTag(SafeCyclingCrossingExposureCalculator.NODE_TAGS, List.of(
                Map.of(),
                Map.of("crossing:signals", "yes"),
                Map.of()
        ));
        way.setTag(SafeCyclingCrossingExposureCalculator.EDGE_DISTANCE, 1000.0);

        parser.handleWayTags(0, edgeIntAccess, way, IntsRef.EMPTY);

        assertEquals(
                0.46063182670163516,
                encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.ADJUSTED_SCORE)
                        .getDecimal(false, 0, edgeIntAccess),
                1e-6
        );
        assertEquals(
                40.0,
                encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_LENGTH_M)
                        .getDecimal(false, 0, edgeIntAccess),
                0.1
        );
    }

    @Test
    void createsGraphHopperImportUnitsForSafeCyclingEncodedValues() {
        SafeCyclingImportRegistry registry = new SafeCyclingImportRegistry(
                new DefaultImportRegistry(),
                COEFFICIENT_CONFIG
        );

        assertNotNull(registry.createImportUnit(SafeCyclingEncodedValues.ADJUSTED_SCORE));
        assertNotNull(registry.createImportUnit(SafeCyclingEncodedValues.CYCLE_LANE));
        assertNotNull(registry.createImportUnit(SafeCyclingEncodedValues.MAXSPEED_SCORE));
        assertNotNull(registry.createImportUnit(SafeCyclingEncodedValues.CROSSING_SCORE_DELTA));
    }

    @Test
    void scoresLeftSideLaneForReverseTraversal() throws Exception {
        EncodingManager encodingManager = encodingManager();
        SafeCyclingScoreConfig scoreConfig = SafeCyclingScoreConfigLoader.load(COEFFICIENT_CONFIG);
        SafeCyclingTagParser parser = new SafeCyclingTagParser(encodingManager, scoreConfig);
        EdgeIntAccess edgeIntAccess = ArrayEdgeIntAccess.createFromBytes(encodingManager.getBytesForFlags());
        ReaderWay way = new ReaderWay(125);
        way.setTags(Map.of(
                "highway", "residential",
                "maxspeed", "50",
                "lanes", "2",
                "cycleway:left", "lane"
        ));

        parser.handleWayTags(0, edgeIntAccess, way, IntsRef.EMPTY);

        assertFalse(encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.CYCLE_LANE)
                .getBool(false, 0, edgeIntAccess));
        assertTrue(encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.CYCLE_LANE)
                .getBool(true, 0, edgeIntAccess));
    }

    private EncodingManager encodingManager() {
        EncodingManager.Builder builder = EncodingManager.start();
        builder.add(new DecimalEncodedValueImpl(SafeCyclingEncodedValues.ADJUSTED_SCORE, 20, 0.000001, true));
        builder.add(new DecimalEncodedValueImpl(SafeCyclingEncodedValues.MAXSPEED_SCORE, 21, 0.000001, true));
        builder.add(new DecimalEncodedValueImpl(SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED, 20, 0.000001, true));
        builder.add(new DecimalEncodedValueImpl(SafeCyclingEncodedValues.CROSSING_LENGTH_M, 24, 0.01, true));
        builder.add(new DecimalEncodedValueImpl(SafeCyclingEncodedValues.CROSSING_SCORE, 20, 0.000001, true));
        builder.add(new DecimalEncodedValueImpl(
                SafeCyclingEncodedValues.CROSSING_SCORE_DELTA,
                21,
                -1.0,
                0.000001,
                false,
                true,
                false
        ));
        builder.add(new IntEncodedValueImpl(SafeCyclingEncodedValues.CROSSING_NODE_COUNT, 10, true));
        builder.add(new SimpleBooleanEncodedValue(SafeCyclingEncodedValues.INDEPENDENT_LANE, true));
        builder.add(new SimpleBooleanEncodedValue(SafeCyclingEncodedValues.SEPARATED_LANE, true));
        builder.add(new SimpleBooleanEncodedValue(SafeCyclingEncodedValues.CYCLE_LANE, true));
        builder.add(new SimpleBooleanEncodedValue(SafeCyclingEncodedValues.SAFETY_LANE, true));
        builder.add(new SimpleBooleanEncodedValue(SafeCyclingEncodedValues.PUSH_LANE, true));
        builder.add(new SimpleBooleanEncodedValue(SafeCyclingEncodedValues.BANNED_LANE, true));
        builder.add(new SimpleBooleanEncodedValue(SafeCyclingEncodedValues.SHARED_LANE, true));
        builder.add(new SimpleBooleanEncodedValue(SafeCyclingEncodedValues.HAS_PARKING, true));
        builder.add(new SimpleBooleanEncodedValue(SafeCyclingEncodedValues.IS_CROSSING, true));
        return builder.build();
    }

    private PointList pointList(double... distancesMeters) {
        PointList pointList = new PointList(distancesMeters.length, false);
        for (double distance : distancesMeters) {
            pointList.add(0.0, lonForMeters(distance));
        }
        return pointList;
    }

    private double lonForMeters(double distance) {
        return Math.toDegrees(distance / 6_371_000.0);
    }
}
