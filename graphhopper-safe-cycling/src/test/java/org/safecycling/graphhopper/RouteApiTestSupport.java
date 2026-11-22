package org.safecycling.graphhopper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.graphhopper.GHResponse;
import com.graphhopper.ResponsePath;
import com.graphhopper.util.PointList;

/** Helpers for testing {@link SafeCyclingRouteApi} and {@link SafeCyclingApiResource} without a graph. */
final class RouteApiTestSupport {
    static final ObjectMapper MAPPER = new ObjectMapper();
    static final String HAMBURG_POINTS =
            "\"start_lat\":53.6018,\"start_lon\":9.9584,\"end_lat\":53.5404,\"end_lon\":10.0039";
    static final String MUNICH_HAMBURG_POINTS =
            "\"start_lat\":48.137,\"start_lon\":11.575,\"end_lat\":53.551,\"end_lon\":9.993";

    private RouteApiTestSupport() {
    }

    static SafeCyclingApiSettings settings(int maxConcurrentSearches, long busyWaitMillis, long timeoutMillis) {
        return new SafeCyclingApiSettings(maxConcurrentSearches, busyWaitMillis, timeoutMillis, 300_000.0);
    }

    static SafeCyclingRouteApi api(SafeCyclingRouteApi.RouteEngine engine) {
        return new SafeCyclingRouteApi(engine, MAPPER, settings(4, 100, 20_000));
    }

    static String body(String extra) {
        return "{" + HAMBURG_POINTS + (extra.isEmpty() ? "" : "," + extra) + "}";
    }

    static GHResponse okResponse() {
        PointList points = new PointList(2, false);
        points.add(53.6018, 9.9584);
        points.add(53.5404, 10.0039);
        ResponsePath path = new ResponsePath();
        path.setPoints(points);
        path.setDistance(8886.1);
        path.setTime(2_000_000L);
        GHResponse response = new GHResponse();
        response.add(path);
        return response;
    }

    static GHResponse errorResponse(Throwable error) {
        GHResponse response = new GHResponse();
        response.addError(error);
        return response;
    }
}
