package org.safecycling.graphhopper;

public record CrossingExposure(double lengthMeters, int nodeCount) {
    public static final CrossingExposure NONE = new CrossingExposure(0.0, 0);
}
