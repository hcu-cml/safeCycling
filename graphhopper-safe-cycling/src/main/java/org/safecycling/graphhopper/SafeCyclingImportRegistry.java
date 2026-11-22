package org.safecycling.graphhopper;

import com.graphhopper.routing.ev.DecimalEncodedValueImpl;
import com.graphhopper.routing.ev.ImportRegistry;
import com.graphhopper.routing.ev.ImportUnit;
import com.graphhopper.routing.ev.IntEncodedValueImpl;
import com.graphhopper.routing.ev.SimpleBooleanEncodedValue;

import java.io.IOException;
import java.nio.file.Path;

public final class SafeCyclingImportRegistry implements ImportRegistry {
    public static final String CONFIG_PATH_KEY = "safe_cycling.coefficient_config";
    public static final String LANE_NORMALIZATION_MAX_KEY = "safe_cycling.lane_score_normalization_max";

    // Encoded value layouts. These are persisted in the graph properties: changing any of them requires a
    // full reimport, so existing graph caches would no longer load.
    static final double SCORE_FACTOR = 0.000001;
    static final int SCORE_BITS = 20;
    static final int MAXSPEED_SCORE_BITS = 21;
    static final int LANE_SCORE_BITS = 20;
    static final int CROSSING_LENGTH_BITS = 24;
    static final double CROSSING_LENGTH_FACTOR = 0.01;
    static final int CROSSING_DELTA_BITS = 21;
    static final double CROSSING_DELTA_MIN = -1.0;
    static final int CROSSING_NODE_COUNT_BITS = 10;

    private final ImportRegistry delegate;
    private final Path defaultCoefficientConfig;

    public SafeCyclingImportRegistry(ImportRegistry delegate, Path defaultCoefficientConfig) {
        this.delegate = delegate;
        this.defaultCoefficientConfig = defaultCoefficientConfig;
    }

    @Override
    public ImportUnit createImportUnit(String name) {
        return switch (name) {
            case SafeCyclingEncodedValues.ADJUSTED_SCORE -> adjustedScoreUnit();
            case SafeCyclingEncodedValues.MAXSPEED_SCORE -> decimalNoopUnit(name, MAXSPEED_SCORE_BITS, SCORE_FACTOR);
            case SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED -> decimalNoopUnit(name, LANE_SCORE_BITS, SCORE_FACTOR);
            case SafeCyclingEncodedValues.CROSSING_LENGTH_M ->
                    decimalNoopUnit(name, CROSSING_LENGTH_BITS, CROSSING_LENGTH_FACTOR);
            case SafeCyclingEncodedValues.CROSSING_SCORE -> decimalNoopUnit(name, SCORE_BITS, SCORE_FACTOR);
            case SafeCyclingEncodedValues.CROSSING_SCORE_DELTA ->
                    signedDecimalNoopUnit(name, CROSSING_DELTA_BITS, SCORE_FACTOR, CROSSING_DELTA_MIN);
            case SafeCyclingEncodedValues.CROSSING_NODE_COUNT -> intNoopUnit(name, CROSSING_NODE_COUNT_BITS);
            case SafeCyclingEncodedValues.INDEPENDENT_LANE,
                 SafeCyclingEncodedValues.SEPARATED_LANE,
                 SafeCyclingEncodedValues.CYCLE_LANE,
                 SafeCyclingEncodedValues.SAFETY_LANE,
                 SafeCyclingEncodedValues.PUSH_LANE,
                 SafeCyclingEncodedValues.BANNED_LANE,
                 SafeCyclingEncodedValues.SHARED_LANE,
                 SafeCyclingEncodedValues.HAS_PARKING,
                 SafeCyclingEncodedValues.IS_CROSSING -> booleanNoopUnit(name);
            default -> delegate.createImportUnit(name);
        };
    }

    private ImportUnit adjustedScoreUnit() {
        return ImportUnit.create(
                SafeCyclingEncodedValues.ADJUSTED_SCORE,
                properties -> new DecimalEncodedValueImpl(
                        SafeCyclingEncodedValues.ADJUSTED_SCORE,
                        SCORE_BITS,
                        SCORE_FACTOR,
                        true
                ),
                (lookup, properties) -> {
                    String configuredPath = properties.getString(
                            CONFIG_PATH_KEY,
                            defaultCoefficientConfig.toString()
                    );
                    try {
                        // load() also checks the clamp range against the score encoded values.
                        SafeCyclingScoreConfig scoreConfig = SafeCyclingScoreConfigLoader.load(Path.of(configuredPath));
                        double laneNormalizationMax = properties.getDouble(LANE_NORMALIZATION_MAX_KEY, 8.0);
                        SafeCyclingEncodingLimits.validateLaneNormalizationMax(laneNormalizationMax);
                        return new SafeCyclingTagParser(lookup, scoreConfig, laneNormalizationMax);
                    } catch (IOException e) {
                        throw new IllegalStateException("Could not load safe-cycling coefficient config: " + configuredPath, e);
                    }
                },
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
        );
    }

    private ImportUnit decimalNoopUnit(String name, int bits, double factor) {
        return ImportUnit.create(
                name,
                properties -> new DecimalEncodedValueImpl(name, bits, factor, true),
                (lookup, properties) -> (edgeId, edgeIntAccess, way, relationFlags) -> {
                }
        );
    }

    private ImportUnit signedDecimalNoopUnit(String name, int bits, double factor, double minValue) {
        return ImportUnit.create(
                name,
                properties -> new DecimalEncodedValueImpl(name, bits, minValue, factor, false, true, false),
                (lookup, properties) -> (edgeId, edgeIntAccess, way, relationFlags) -> {
                }
        );
    }

    private ImportUnit intNoopUnit(String name, int bits) {
        return ImportUnit.create(
                name,
                properties -> new IntEncodedValueImpl(name, bits, true),
                (lookup, properties) -> (edgeId, edgeIntAccess, way, relationFlags) -> {
                }
        );
    }

    private ImportUnit booleanNoopUnit(String name) {
        return ImportUnit.create(
                name,
                properties -> new SimpleBooleanEncodedValue(name, true),
                (lookup, properties) -> (edgeId, edgeIntAccess, way, relationFlags) -> {
                }
        );
    }
}
