package org.safecycling.graphhopper;

import com.graphhopper.config.Profile;
import com.graphhopper.routing.WeightingFactory;
import com.graphhopper.routing.ev.DecimalEncodedValueImpl;
import com.graphhopper.routing.ev.SimpleBooleanEncodedValue;
import com.graphhopper.routing.util.EncodingManager;
import com.graphhopper.routing.weighting.Weighting;
import com.graphhopper.util.PMap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SafeCyclingWeightingFactoryTest {
    @Test
    void createsSafeCyclingWeightingForSafeCyclingProfile() {
        SafeCyclingWeightingFactory factory = new SafeCyclingWeightingFactory(
                encodingManager(),
                failDelegate()
        );

        Weighting weighting = factory.createWeighting(
                new Profile("safe_cycling").setWeighting(SafeCyclingWeighting.NAME),
                new PMap().putObject(SafeCyclingWeightingFactory.X_HINT, 0.0)
                        .putObject(SafeCyclingWeightingFactory.Y_HINT, 1.0),
                false
        );

        assertInstanceOf(SafeCyclingWeighting.class, weighting);
        assertEquals(SafeCyclingWeighting.NAME, weighting.getName());
    }

    @Test
    void defaultsToBalancedSliderPositionLikeTheHttpApi() {
        SafeCyclingWeightingFactory factory = new SafeCyclingWeightingFactory(encodingManager(), failDelegate());

        SafeCyclingWeighting weighting = (SafeCyclingWeighting) factory.createWeighting(
                new Profile("safe_cycling").setWeighting("custom"),
                new PMap(),
                false
        );

        assertEquals(SafeCyclingWeightingFormula.DEFAULT_X, weighting.x());
        assertEquals(SafeCyclingWeightingFormula.DEFAULT_Y, weighting.y());
        assertEquals(1.0, weighting.x());
        assertEquals(1.0, weighting.y());
    }

    @Test
    void rejectsSliderPositionsOffTheSegments() {
        SafeCyclingWeightingFactory factory = new SafeCyclingWeightingFactory(encodingManager(), failDelegate());
        Profile profile = new Profile("safe_cycling").setWeighting("custom");

        for (double[] xy : new double[][]{{0.5, 0.5}, {2.0, 1.0}, {1.0, -0.5}, {Double.NaN, 1.0}}) {
            assertThrows(IllegalArgumentException.class, () -> factory.createWeighting(
                    profile,
                    new PMap().putObject(SafeCyclingWeightingFactory.X_HINT, xy[0])
                            .putObject(SafeCyclingWeightingFactory.Y_HINT, xy[1]),
                    false
            ));
        }
    }

    private WeightingFactory failDelegate() {
        return (profile, requestHints, disableTurnCosts) -> {
            throw new AssertionError("delegate should not be called");
        };
    }

    private EncodingManager encodingManager() {
        EncodingManager.Builder builder = EncodingManager.start();
        builder.add(new DecimalEncodedValueImpl(SafeCyclingEncodedValues.ADJUSTED_SCORE, 20, 0.000001, false));
        builder.add(new DecimalEncodedValueImpl("bike_average_speed", 5, 0.5, true));
        builder.add(new DecimalEncodedValueImpl(SafeCyclingEncodedValues.CROSSING_LENGTH_M, 24, 0.01, false));
        builder.add(new DecimalEncodedValueImpl(
                SafeCyclingEncodedValues.CROSSING_SCORE_DELTA,
                21,
                -1.0,
                0.000001,
                false,
                false,
                false
        ));
        builder.add(new SimpleBooleanEncodedValue(SafeCyclingEncodedValues.PUSH_LANE));
        builder.add(new SimpleBooleanEncodedValue("bike_access", true));
        return builder.build();
    }
}
