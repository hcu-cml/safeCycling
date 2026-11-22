package org.safecycling.graphhopper;

import com.graphhopper.GraphHopperConfig;
import io.dropwizard.lifecycle.Managed;

public final class SafeCyclingGraphHopperManaged implements Managed {
    private final SafeCyclingGraphHopper graphHopper;

    public SafeCyclingGraphHopperManaged(GraphHopperConfig config) {
        this.graphHopper = SafeCyclingGraphHopperCli.createHopper(config);
    }

    public SafeCyclingGraphHopper getGraphHopper() {
        return graphHopper;
    }

    @Override
    public void start() {
        graphHopper.importOrLoad();
    }

    @Override
    public void stop() {
        graphHopper.close();
    }
}
