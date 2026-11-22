package org.safecycling.graphhopper;

import com.graphhopper.config.Profile;
import com.graphhopper.routing.WeightingFactory;
import com.graphhopper.routing.util.EncodingManager;
import com.graphhopper.routing.weighting.Weighting;
import com.graphhopper.util.PMap;

import java.util.Locale;

public final class SafeCyclingWeightingFactory implements WeightingFactory {
    public static final String X_HINT = "safe_cycling.x";
    public static final String Y_HINT = "safe_cycling.y";
    /** Defaults to the balanced corner (x=1, y=1), the same default the HTTP API and the CLI use. */
    private static final double DEFAULT_X = SafeCyclingWeightingFormula.DEFAULT_X;
    private static final double DEFAULT_Y = SafeCyclingWeightingFormula.DEFAULT_Y;

    private final EncodingManager encodingManager;
    private final WeightingFactory delegate;

    public SafeCyclingWeightingFactory(EncodingManager encodingManager, WeightingFactory delegate) {
        this.encodingManager = encodingManager;
        this.delegate = delegate;
    }

    @Override
    public Weighting createWeighting(Profile profile, PMap requestHints, boolean disableTurnCosts) {
        boolean safeCyclingProfile = SafeCyclingWeighting.NAME.equals(profile.getWeighting().toLowerCase(Locale.ROOT))
                || SafeCyclingWeighting.NAME.equals(profile.getName().toLowerCase(Locale.ROOT));
        if (!safeCyclingProfile) {
            return delegate.createWeighting(profile, requestHints, disableTurnCosts);
        }

        double x = requestHints.getDouble(X_HINT, requestHints.getDouble("x", profile.getHints().getDouble("x", DEFAULT_X)));
        double y = requestHints.getDouble(Y_HINT, requestHints.getDouble("y", profile.getHints().getDouble("y", DEFAULT_Y)));
        if (!SafeCyclingWeightingFormula.isOnSliderSegments(x, y)) {
            throw new IllegalArgumentException(String.format(
                    Locale.ROOT,
                    "Invalid safe-cycling weighting parameters x=%s, y=%s: require x=1 and 0<=y<=1, or y=1 and 0<=x<=1",
                    x,
                    y
            ));
        }
        return new SafeCyclingWeighting(encodingManager, x, y);
    }
}
