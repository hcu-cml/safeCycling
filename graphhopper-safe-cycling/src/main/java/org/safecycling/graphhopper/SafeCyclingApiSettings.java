package org.safecycling.graphhopper;

import com.graphhopper.GraphHopperConfig;
import com.graphhopper.routing.RouterConfig;

/**
 * Request-handling limits of the Safe Cycling API.
 *
 * @param maxConcurrentSearches   number of GraphHopper searches allowed to run at the same time
 *                                ({@code safe_cycling.max_concurrent_searches}); a compare uses up to 3
 * @param busyWaitMillis          how long a request waits for a free search slot before answering {@code busy}
 *                                ({@code safe_cycling.busy_wait_ms})
 * @param routingTimeoutMillis    GraphHopper search timeout ({@code routing.timeout_ms}); used to tell a timed-out
 *                                search apart from a genuine "connection not found"
 * @param maxBeelineDistanceMeters maximum start/end straight-line distance
 *                                ({@code routing.non_ch.max_waypoint_distance})
 */
public record SafeCyclingApiSettings(
        int maxConcurrentSearches,
        long busyWaitMillis,
        long routingTimeoutMillis,
        double maxBeelineDistanceMeters
) {
    public static final String MAX_CONCURRENT_SEARCHES_KEY = "safe_cycling.max_concurrent_searches";
    public static final String BUSY_WAIT_MS_KEY = "safe_cycling.busy_wait_ms";
    public static final int DEFAULT_MAX_CONCURRENT_SEARCHES = 4;
    public static final long DEFAULT_BUSY_WAIT_MILLIS = 2000L;

    public SafeCyclingApiSettings {
        if (maxConcurrentSearches < 1) {
            throw new IllegalArgumentException(MAX_CONCURRENT_SEARCHES_KEY + " must be >= 1, got " + maxConcurrentSearches);
        }
        if (busyWaitMillis < 0) {
            throw new IllegalArgumentException(BUSY_WAIT_MS_KEY + " must be >= 0, got " + busyWaitMillis);
        }
        if (routingTimeoutMillis <= 0) {
            throw new IllegalArgumentException("routing timeout must be > 0, got " + routingTimeoutMillis);
        }
        if (!(maxBeelineDistanceMeters > 0.0)) {
            throw new IllegalArgumentException("max beeline distance must be > 0, got " + maxBeelineDistanceMeters);
        }
    }

    public static SafeCyclingApiSettings from(GraphHopperConfig config, RouterConfig routerConfig) {
        return new SafeCyclingApiSettings(
                config.getInt(MAX_CONCURRENT_SEARCHES_KEY, DEFAULT_MAX_CONCURRENT_SEARCHES),
                config.getLong(BUSY_WAIT_MS_KEY, DEFAULT_BUSY_WAIT_MILLIS),
                routerConfig.getTimeoutMillis(),
                routerConfig.getNonChMaxWaypointDistance()
        );
    }

    public static SafeCyclingApiSettings defaults(RouterConfig routerConfig) {
        return new SafeCyclingApiSettings(
                DEFAULT_MAX_CONCURRENT_SEARCHES,
                DEFAULT_BUSY_WAIT_MILLIS,
                routerConfig.getTimeoutMillis(),
                routerConfig.getNonChMaxWaypointDistance()
        );
    }
}
