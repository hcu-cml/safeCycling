package org.safecycling.graphhopper;

import java.util.Locale;

/**
 * Checks, before an import starts, that every value the tag parser will write fits into the safe-cycling
 * encoded values defined in {@link SafeCyclingImportRegistry}. Otherwise {@code DecimalEncodedValue.setDecimal}
 * throws in the middle of a country-scale import.
 */
public final class SafeCyclingEncodingLimits {
    /** Largest adjusted/crossing score the 20-bit, 1e-6 encoded values can store. */
    public static final double MAX_STORABLE_SCORE = maxStorable(
            SafeCyclingImportRegistry.SCORE_BITS, SafeCyclingImportRegistry.SCORE_FACTOR, 0.0);
    /** Smallest crossing score delta the signed 21-bit encoded value can store. */
    public static final double MIN_STORABLE_CROSSING_DELTA = SafeCyclingImportRegistry.CROSSING_DELTA_MIN;
    /** Largest crossing score delta the signed 21-bit encoded value can store. */
    public static final double MAX_STORABLE_CROSSING_DELTA = maxStorable(
            SafeCyclingImportRegistry.CROSSING_DELTA_BITS,
            SafeCyclingImportRegistry.SCORE_FACTOR,
            SafeCyclingImportRegistry.CROSSING_DELTA_MIN
    );
    /** Largest normalized lane score the 20-bit, 1e-6 encoded value can store. */
    public static final double MAX_STORABLE_LANE_SCORE = maxStorable(
            SafeCyclingImportRegistry.LANE_SCORE_BITS, SafeCyclingImportRegistry.SCORE_FACTOR, 0.0);
    /** SafeCyclingTagProcessor resets lane counts above 8 to 1, so 8 is the largest lane count it emits. */
    static final double MAX_PROCESSED_LANES = 8.0;
    /** Score written when the config has no default_score and no lane model applies. */
    static final double FALLBACK_SCORE = 1.0;

    private SafeCyclingEncodingLimits() {
    }

    /** Validates the clamp range of a coefficient config against the score encoded values. */
    public static void validateScoreConfig(SafeCyclingScoreConfig config, String source) {
        double clampMin = config.clampMin();
        double clampMax = config.clampMax();
        if (!Double.isFinite(clampMin) || !Double.isFinite(clampMax)) {
            throw invalid(source, "clamp values must be finite numbers, got [%s, %s]", clampMin, clampMax);
        }
        if (clampMin > clampMax) {
            throw invalid(source, "clamp minimum %s is greater than clamp maximum %s", clampMin, clampMax);
        }
        // Stored scores are always clamped, except the fallback score used when default_score is missing.
        double lowest = config.defaultScore() == null ? Math.min(clampMin, FALLBACK_SCORE) : clampMin;
        double highest = config.defaultScore() == null ? Math.max(clampMax, FALLBACK_SCORE) : clampMax;
        if (lowest < 0.0) {
            throw invalid(source, "clamp minimum must be >= 0 because %s is unsigned, got %s",
                    SafeCyclingEncodedValues.ADJUSTED_SCORE, lowest);
        }
        if (!fits(highest, SafeCyclingImportRegistry.SCORE_FACTOR, MAX_STORABLE_SCORE)) {
            throw invalid(source, "clamp maximum %s exceeds %s, the largest value %s and %s can store",
                    highest, MAX_STORABLE_SCORE, SafeCyclingEncodedValues.ADJUSTED_SCORE,
                    SafeCyclingEncodedValues.CROSSING_SCORE);
        }
        double spread = highest - lowest;
        if (-spread < MIN_STORABLE_CROSSING_DELTA
                || !fits(spread, SafeCyclingImportRegistry.SCORE_FACTOR, MAX_STORABLE_CROSSING_DELTA)) {
            throw invalid(source, "clamp range [%s, %s] is wider than %s: %s stores deltas in [%s, %s]",
                    lowest, highest, -MIN_STORABLE_CROSSING_DELTA, SafeCyclingEncodedValues.CROSSING_SCORE_DELTA,
                    MIN_STORABLE_CROSSING_DELTA, MAX_STORABLE_CROSSING_DELTA);
        }
    }

    /** Validates {@code safe_cycling.lane_score_normalization_max} against the lane score encoded value. */
    public static void validateLaneNormalizationMax(double laneNormalizationMax) {
        double minimum = MAX_PROCESSED_LANES / MAX_STORABLE_LANE_SCORE;
        if (!Double.isFinite(laneNormalizationMax) || laneNormalizationMax <= 0.0
                || !fits(MAX_PROCESSED_LANES / laneNormalizationMax, SafeCyclingImportRegistry.SCORE_FACTOR,
                MAX_STORABLE_LANE_SCORE)) {
            throw new IllegalArgumentException(String.format(
                    Locale.ROOT,
                    "%s must be >= %.4f (lane counts go up to %.0f and %s stores at most %s), got %s",
                    SafeCyclingImportRegistry.LANE_NORMALIZATION_MAX_KEY,
                    minimum,
                    MAX_PROCESSED_LANES,
                    SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED,
                    MAX_STORABLE_LANE_SCORE,
                    laneNormalizationMax
            ));
        }
    }

    private static double maxStorable(int bits, double factor, double minValue) {
        long minInt = Math.round(minValue / factor);
        long maxInt = minInt + (1L << bits) - 1L;
        return maxInt * factor;
    }

    /** Same overflow test as DecimalEncodedValueImpl.setDecimal: value / factor must not exceed the max int. */
    private static boolean fits(double value, double factor, double maxStorable) {
        return value / factor <= Math.round(maxStorable / factor);
    }

    private static IllegalArgumentException invalid(String source, String format, Object... args) {
        return new IllegalArgumentException(
                "Invalid safe-cycling coefficient config " + source + ": " + String.format(Locale.ROOT, format, args)
        );
    }
}
