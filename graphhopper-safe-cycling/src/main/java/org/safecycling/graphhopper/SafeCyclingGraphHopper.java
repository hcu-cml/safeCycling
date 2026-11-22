package org.safecycling.graphhopper;

import com.graphhopper.GraphHopper;
import com.graphhopper.routing.DefaultWeightingFactory;
import com.graphhopper.routing.WeightingFactory;

public final class SafeCyclingGraphHopper extends GraphHopper {
    @Override
    protected WeightingFactory createWeightingFactory() {
        return new SafeCyclingWeightingFactory(
                getEncodingManager(),
                new DefaultWeightingFactory(getBaseGraph(), getEncodingManager())
        );
    }
}
