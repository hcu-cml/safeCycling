package org.safecycling.graphhopper;

import com.graphhopper.routing.ev.ArrayEdgeIntAccess;
import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.ev.DefaultImportRegistry;
import com.graphhopper.routing.ev.EdgeIntAccess;
import com.graphhopper.routing.ev.EncodedValue;
import com.graphhopper.routing.ev.ImportUnit;
import com.graphhopper.routing.util.EncodingManager;
import com.graphhopper.util.PMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeCyclingEncodingLimitsTest {
    private static final Path COEFFICIENT_CONFIG = Path.of("..", "config", "graphhopper", "safe_cycling_coefficients.json");

    @TempDir
    Path tempDir;

    @Test
    void limitsMatchTheRegisteredEncodedValues() {
        EncodingManager encodingManager = encodingManager();
        EdgeIntAccess access = ArrayEdgeIntAccess.createFromBytes(encodingManager.getBytesForFlags());
        DecimalEncodedValue score = encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.ADJUSTED_SCORE);
        DecimalEncodedValue crossingScore = encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_SCORE);
        DecimalEncodedValue delta = encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_SCORE_DELTA);
        DecimalEncodedValue lanes = encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED);

        assertEquals(score.getMaxStorableDecimal(), SafeCyclingEncodingLimits.MAX_STORABLE_SCORE, 1e-12);
        assertEquals(crossingScore.getMaxStorableDecimal(), SafeCyclingEncodingLimits.MAX_STORABLE_SCORE, 1e-12);
        assertEquals(delta.getMaxStorableDecimal(), SafeCyclingEncodingLimits.MAX_STORABLE_CROSSING_DELTA, 1e-12);
        assertEquals(delta.getMinStorableDecimal(), SafeCyclingEncodingLimits.MIN_STORABLE_CROSSING_DELTA, 1e-12);
        assertEquals(lanes.getMaxStorableDecimal(), SafeCyclingEncodingLimits.MAX_STORABLE_LANE_SCORE, 1e-12);
        // The production clamp range [0, 1] and full-range deltas are storable.
        assertDoesNotThrow(() -> score.setDecimal(false, 0, access, 1.0));
        assertDoesNotThrow(() -> delta.setDecimal(false, 0, access, -1.0));
        assertDoesNotThrow(() -> lanes.setDecimal(false, 0, access, 8.0 / 8.0));
        // What the guard exists for: GraphHopper throws mid-import on overflow.
        assertThrows(IllegalArgumentException.class, () -> score.setDecimal(false, 0, access, 1.1));
        assertThrows(IllegalArgumentException.class, () -> delta.setDecimal(false, 0, access, -1.1));
        assertThrows(IllegalArgumentException.class, () -> lanes.setDecimal(false, 0, access, 8.0 / 7.5));
    }

    @Test
    void acceptsTheProductionCoefficientConfig() throws Exception {
        SafeCyclingScoreConfig config = SafeCyclingScoreConfigLoader.load(COEFFICIENT_CONFIG);

        assertEquals(0.0, config.clampMin());
        assertEquals(1.0, config.clampMax());
        assertDoesNotThrow(() -> SafeCyclingEncodingLimits.validateLaneNormalizationMax(8.0));
        assertDoesNotThrow(() -> SafeCyclingEncodingLimits.validateLaneNormalizationMax(7.63));
    }

    @Test
    void rejectsClampRangesThatOverflowTheScoreEncodedValues() {
        assertInvalidClamp("[0.0, 1.1]", "exceeds");
        assertInvalidClamp("[0.0, 1.048575]", "exceeds");
        assertInvalidClamp("[-0.1, 0.5]", ">= 0");
        assertInvalidClamp("[0.0, 1.01]", "wider");
        assertInvalidClamp("[0.8, 0.2]", "greater");
        assertValidClamp("[0.0, 1.0]");
        assertValidClamp("[0.05, 1.04]");
    }

    @Test
    void missingDefaultScoreKeepsTheFallbackScoreStorable() {
        SafeCyclingScoreConfig narrow = config(0.0, 0.5, null);
        SafeCyclingScoreConfig shifted = config(0.04, 1.04, null);

        assertDoesNotThrow(() -> SafeCyclingEncodingLimits.validateScoreConfig(narrow, "test"));
        // Without default_score the parser can write 1.0, so [0.04, 1.04] stays within one unit of delta.
        assertDoesNotThrow(() -> SafeCyclingEncodingLimits.validateScoreConfig(shifted, "test"));
        assertThrows(IllegalArgumentException.class,
                () -> SafeCyclingEncodingLimits.validateScoreConfig(config(-0.01, 0.5, null), "test"));
    }

    @Test
    void rejectsLaneNormalizationMaximaThatOverflowTheLaneScore() {
        for (double invalid : new double[]{7.5, 4.0, 0.0, -8.0, Double.NaN, Double.POSITIVE_INFINITY}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> SafeCyclingEncodingLimits.validateLaneNormalizationMax(invalid));
            assertTrue(error.getMessage().contains(SafeCyclingImportRegistry.LANE_NORMALIZATION_MAX_KEY), error.getMessage());
            assertTrue(error.getMessage().contains("7.6294"), error.getMessage());
        }
    }

    @Test
    void importRegistryValidatesBeforeCreatingTheTagParser() throws Exception {
        Path badClamp = writeConfig("[0.0, 1.5]");
        EncodingManager encodingManager = encodingManager();

        ImportUnit unit = new SafeCyclingImportRegistry(new DefaultImportRegistry(), COEFFICIENT_CONFIG)
                .createImportUnit(SafeCyclingEncodedValues.ADJUSTED_SCORE);

        IllegalArgumentException laneError = assertThrows(IllegalArgumentException.class, () -> unit.getCreateTagParser()
                .apply(encodingManager, new PMap().putObject(SafeCyclingImportRegistry.LANE_NORMALIZATION_MAX_KEY, 6.0)));
        assertTrue(laneError.getMessage().contains(SafeCyclingImportRegistry.LANE_NORMALIZATION_MAX_KEY));
        IllegalArgumentException clampError = assertThrows(IllegalArgumentException.class, () -> unit.getCreateTagParser()
                .apply(encodingManager, new PMap().putObject(SafeCyclingImportRegistry.CONFIG_PATH_KEY, badClamp.toString())));
        assertTrue(clampError.getMessage().contains(badClamp.toString()));
        assertDoesNotThrow(() -> unit.getCreateTagParser().apply(encodingManager, new PMap()));
    }

    private void assertInvalidClamp(String clamp, String expectedMessagePart) {
        Path file = writeConfig(clamp);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> SafeCyclingScoreConfigLoader.load(file), clamp);
        assertTrue(error.getMessage().contains(file.toString()), error.getMessage());
        assertTrue(error.getMessage().contains(expectedMessagePart), error.getMessage());
    }

    private void assertValidClamp(String clamp) {
        Path file = writeConfig(clamp);
        assertDoesNotThrow(() -> SafeCyclingScoreConfigLoader.load(file), clamp);
    }

    private Path writeConfig(String clamp) {
        try {
            Path file = Files.createTempFile(tempDir, "coefficients", ".json");
            Files.writeString(file, "{\"version\":\"test\",\"lane_type_order\":[\"shared_lane\"],"
                    + "\"lane_models\":{\"shared_lane\":{\"intercept\":0.5,\"terms\":{}}},"
                    + "\"overrides\":{},\"clamp\":" + clamp + ",\"default_score\":1.0}");
            return file;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SafeCyclingScoreConfig config(double clampMin, double clampMax, Double defaultScore) {
        return new SafeCyclingScoreConfig("test", List.of(), List.of(), Map.of(), Map.of(), Map.of(),
                clampMin, clampMax, defaultScore);
    }

    private static EncodingManager encodingManager() {
        SafeCyclingImportRegistry registry = new SafeCyclingImportRegistry(new DefaultImportRegistry(), COEFFICIENT_CONFIG);
        EncodingManager.Builder builder = EncodingManager.start();
        PMap properties = new PMap();
        for (String name : List.of(
                SafeCyclingEncodedValues.ADJUSTED_SCORE,
                SafeCyclingEncodedValues.MAXSPEED_SCORE,
                SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED,
                SafeCyclingEncodedValues.CROSSING_LENGTH_M,
                SafeCyclingEncodedValues.CROSSING_SCORE,
                SafeCyclingEncodedValues.CROSSING_SCORE_DELTA,
                SafeCyclingEncodedValues.CROSSING_NODE_COUNT,
                SafeCyclingEncodedValues.INDEPENDENT_LANE,
                SafeCyclingEncodedValues.SEPARATED_LANE,
                SafeCyclingEncodedValues.CYCLE_LANE,
                SafeCyclingEncodedValues.SAFETY_LANE,
                SafeCyclingEncodedValues.PUSH_LANE,
                SafeCyclingEncodedValues.BANNED_LANE,
                SafeCyclingEncodedValues.SHARED_LANE,
                SafeCyclingEncodedValues.HAS_PARKING,
                SafeCyclingEncodedValues.IS_CROSSING
        )) {
            EncodedValue encodedValue = registry.createImportUnit(name).getCreateEncodedValue().apply(properties);
            builder.add(encodedValue);
        }
        return builder.build();
    }
}
