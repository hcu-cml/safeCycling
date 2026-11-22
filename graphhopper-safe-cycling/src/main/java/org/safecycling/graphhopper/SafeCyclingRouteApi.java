package org.safecycling.graphhopper;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.graphhopper.GHRequest;
import com.graphhopper.GHResponse;
import com.graphhopper.ResponsePath;
import com.graphhopper.util.DistanceCalcEarth;
import com.graphhopper.util.PointList;
import com.graphhopper.util.details.PathDetail;
import com.graphhopper.util.exceptions.ConnectionNotFoundException;
import com.graphhopper.util.exceptions.MaximumNodesExceededException;
import com.graphhopper.util.exceptions.PointDistanceExceededException;
import com.graphhopper.util.exceptions.PointNotFoundException;
import com.graphhopper.util.shapes.GHPoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

public final class SafeCyclingRouteApi implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(SafeCyclingRouteApi.class);
    private static final String PROFILE = "safe_cycling";
    static final double SAFEST_X_TIE_BREAKER = 0.005;
    private static final double EPS = SafeCyclingWeightingFormula.SLIDER_EPS;
    static final List<Preset> COMPARE_PRESETS = List.of(
            new Preset("fastest", 1.0, 0.0),
            new Preset("balanced", 1.0, 1.0),
            new Preset("safest", 0.0, 1.0)
    );

    /** Seam over {@code GraphHopper.route} so the API can be tested without a graph. */
    @FunctionalInterface
    interface RouteEngine {
        GHResponse route(GHRequest request);
    }

    /** Status code and JSON body of an API call, shared by the Dropwizard resource and the JDK HTTP server. */
    public record ApiResult(int status, ObjectNode body) {
    }

    private final RouteEngine engine;
    private final ObjectMapper mapper;
    private final SafeCyclingApiSettings settings;
    private final SafeCyclingSearchLimiter limiter;
    private final ExecutorService compareExecutor;

    public SafeCyclingRouteApi(SafeCyclingGraphHopper hopper, ObjectMapper mapper) {
        this(hopper, mapper, SafeCyclingApiSettings.defaults(hopper.getRouterConfig()));
    }

    public SafeCyclingRouteApi(SafeCyclingGraphHopper hopper, ObjectMapper mapper, SafeCyclingApiSettings settings) {
        this(hopper::route, mapper, settings);
    }

    SafeCyclingRouteApi(RouteEngine engine, ObjectMapper mapper, SafeCyclingApiSettings settings) {
        this.engine = engine;
        this.mapper = mapper;
        this.settings = settings;
        this.limiter = new SafeCyclingSearchLimiter(settings.maxConcurrentSearches(), settings.busyWaitMillis());
        this.compareExecutor = Executors.newFixedThreadPool(
                settings.maxConcurrentSearches(),
                daemonThreadFactory("safe-cycling-compare-")
        );
    }

    public ObjectNode health() {
        ObjectNode response = mapper.createObjectNode();
        response.put("status", "ok");
        response.put("engine", "graphhopper");
        response.put("profile", PROFILE);
        return response;
    }

    /** Parses and routes a raw request body; never throws, errors are returned as API error bodies. */
    public ApiResult routeRequest(String body) {
        return handle(() -> route(parsePayload(body)));
    }

    /** Parses and compares a raw request body; never throws, errors are returned as API error bodies. */
    public ApiResult compareRequest(String body) {
        return handle(() -> compare(parsePayload(body)));
    }

    public ObjectNode route(JsonNode payload) {
        RouteQuery query = parseQuery(payload, true);
        checkBeelineDistance(query);
        try (SafeCyclingSearchLimiter.Permit ignored = limiter.acquire(1)) {
            return routeFeature(query, query.x(), query.y(), null);
        }
    }

    public ObjectNode compare(JsonNode payload) {
        RouteQuery query = parseQuery(payload, false);
        checkBeelineDistance(query);
        List<ObjectNode> features = new ArrayList<>();
        try (SafeCyclingSearchLimiter.Permit ignored = limiter.acquire(COMPARE_PRESETS.size())) {
            List<Future<ObjectNode>> futures = new ArrayList<>();
            for (Preset preset : COMPARE_PRESETS) {
                futures.add(compareExecutor.submit(() -> routeFeature(query, preset.x(), preset.y(), preset.label())));
            }
            // Wait for every preset before releasing the permits: GraphHopper searches cannot be interrupted,
            // and their run time is bounded by routing.timeout_ms.
            RuntimeException firstFailure = null;
            for (Future<ObjectNode> future : futures) {
                try {
                    features.add(future.get());
                } catch (ExecutionException e) {
                    if (firstFailure == null) {
                        firstFailure = e.getCause() instanceof RuntimeException runtimeException
                                ? runtimeException
                                : new IllegalStateException("Compare preset failed", e.getCause());
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    if (firstFailure == null) {
                        firstFailure = new IllegalStateException("Interrupted while waiting for compare presets", e);
                    }
                }
            }
            if (firstFailure != null) {
                throw firstFailure;
            }
        }
        ObjectNode response = mapper.createObjectNode();
        response.put("type", "FeatureCollection");
        ArrayNode featureArray = response.putArray("features");
        features.forEach(featureArray::add);
        return response;
    }

    @Override
    public void close() {
        compareExecutor.shutdownNow();
    }

    SafeCyclingSearchLimiter limiter() {
        return limiter;
    }

    private ApiResult handle(java.util.function.Supplier<ObjectNode> call) {
        try {
            return new ApiResult(200, call.get());
        } catch (SafeCyclingApiException e) {
            return new ApiResult(e.httpStatus(), e.toJson(mapper));
        } catch (RuntimeException | OutOfMemoryError e) {
            // Never leak exception text to clients; the stack trace stays in the server log.
            LOGGER.error("Unexpected error while handling safe-cycling request", e);
            SafeCyclingApiException error = SafeCyclingApiException.internalError();
            return new ApiResult(error.httpStatus(), error.toJson(mapper));
        }
    }

    JsonNode parsePayload(String body) {
        if (body == null || body.isBlank()) {
            throw SafeCyclingApiException.invalidInput("Request body must be a JSON object.");
        }
        JsonNode payload;
        try {
            payload = mapper.readTree(body);
        } catch (JsonProcessingException e) {
            throw SafeCyclingApiException.invalidInput("Request body is not valid JSON.");
        }
        if (payload == null || !payload.isObject()) {
            throw SafeCyclingApiException.invalidInput("Request body must be a JSON object.");
        }
        return payload;
    }

    RouteQuery parseQuery(JsonNode payload, boolean withSlider) {
        if (payload == null || !payload.isObject()) {
            throw SafeCyclingApiException.invalidInput("Request body must be a JSON object.");
        }
        double startLat = coordinate(payload, "start_lat", 90.0);
        double startLon = coordinate(payload, "start_lon", 180.0);
        double endLat = coordinate(payload, "end_lat", 90.0);
        double endLon = coordinate(payload, "end_lon", 180.0);
        double x = SafeCyclingWeightingFormula.DEFAULT_X;
        double y = SafeCyclingWeightingFormula.DEFAULT_Y;
        if (withSlider) {
            x = optionalNumber(payload, "x", SafeCyclingWeightingFormula.DEFAULT_X);
            y = optionalNumber(payload, "y", SafeCyclingWeightingFormula.DEFAULT_Y);
            validateSlider(x, y);
        }
        JsonNode debugNode = payload.get("debug_details");
        if (debugNode != null && !debugNode.isNull() && !debugNode.isBoolean()) {
            throw SafeCyclingApiException.invalidInput("Field debug_details must be a boolean.");
        }
        boolean debugDetails = debugNode != null && debugNode.isBoolean() && debugNode.booleanValue();
        return new RouteQuery(startLat, startLon, endLat, endLon, x, y, debugDetails);
    }

    static void validateSlider(double x, double y) {
        if (!Double.isFinite(x) || x < -EPS || x > 1.0 + EPS) {
            throw SafeCyclingApiException.invalidInput("Field x must be a number between 0 and 1.");
        }
        if (!Double.isFinite(y) || y < -EPS || y > 1.0 + EPS) {
            throw SafeCyclingApiException.invalidInput("Field y must be a number between 0 and 1.");
        }
        if (!SafeCyclingWeightingFormula.isOnSliderSegments(x, y)) {
            throw SafeCyclingApiException.invalidInput(
                    "Invalid slider position: use x = 1 with 0 <= y <= 1, or y = 1 with 0 <= x <= 1."
            );
        }
    }

    private void checkBeelineDistance(RouteQuery query) {
        double beeline = DistanceCalcEarth.DIST_EARTH.calcDist(
                query.startLat(), query.startLon(), query.endLat(), query.endLon()
        );
        if (beeline > settings.maxBeelineDistanceMeters()) {
            throw routeTooLong(beeline);
        }
    }

    private SafeCyclingApiException routeTooLong(double beelineMeters) {
        String detail = Double.isNaN(beelineMeters)
                ? ""
                : String.format(Locale.ROOT, " (%.0f km)", beelineMeters / 1000.0);
        return new SafeCyclingApiException(
                SafeCyclingApiException.Code.ROUTE_TOO_LONG,
                String.format(
                        Locale.ROOT,
                        "Start and end are too far apart%s: the maximum straight-line distance is %.0f km.",
                        detail,
                        settings.maxBeelineDistanceMeters() / 1000.0
                )
        );
    }

    private ObjectNode routeFeature(RouteQuery query, double x, double y, String label) {
        double effectiveX = effectiveXForRouting(x, y);
        GHRequest request = new GHRequest(List.of(
                new GHPoint(query.startLat(), query.startLon()),
                new GHPoint(query.endLat(), query.endLon())
        ))
                .setProfile(PROFILE)
                .setPathDetails(query.debugDetails()
                        ? SafeCyclingRouteStats.DEBUG_PATH_DETAILS
                        : SafeCyclingRouteStats.PATH_DETAILS)
                .putHint(SafeCyclingWeightingFactory.X_HINT, effectiveX)
                .putHint(SafeCyclingWeightingFactory.Y_HINT, y)
                // The API only returns geometry and stats, so skip turn-instruction generation.
                .putHint("instructions", false);

        long startNanos = System.nanoTime();
        GHResponse response = engine.route(request);
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        if (response.hasErrors()) {
            throw mapRoutingErrors(response.getErrors(), elapsedMillis);
        }
        return toFeature(response.getBest(), x, y, effectiveX, y, label, query.debugDetails());
    }

    SafeCyclingApiException mapRoutingErrors(List<Throwable> errors, long elapsedMillis) {
        for (Throwable error : errors) {
            if (error instanceof PointNotFoundException pointNotFound) {
                int index = pointNotFound.getPointIndex();
                String point = index == 0 ? "start" : index == 1 ? "end" : null;
                String message = point == null
                        ? "A route point could not be matched to the cycling network."
                        : ("start".equals(point) ? "Start" : "End")
                                + " point could not be matched to the cycling network.";
                return new SafeCyclingApiException(SafeCyclingApiException.Code.POINT_NOT_FOUND, message, point);
            }
        }
        for (Throwable error : errors) {
            if (error instanceof PointDistanceExceededException) {
                return routeTooLong(Double.NaN);
            }
            if (error instanceof MaximumNodesExceededException) {
                return timeout();
            }
            if (error instanceof ConnectionNotFoundException) {
                // GraphHopper stops a search silently when routing.timeout_ms is hit and then reports
                // "connection not found"; distinguish the two by the elapsed time.
                if (elapsedMillis >= settings.routingTimeoutMillis()) {
                    return timeout();
                }
                return new SafeCyclingApiException(
                        SafeCyclingApiException.Code.NO_ROUTE,
                        "No cycling route found between the selected points."
                );
            }
        }
        LOGGER.error("Unexpected GraphHopper routing errors: {}", errors);
        for (Throwable error : errors) {
            LOGGER.error("GraphHopper routing error", error);
        }
        return SafeCyclingApiException.internalError();
    }

    private SafeCyclingApiException timeout() {
        return new SafeCyclingApiException(
                SafeCyclingApiException.Code.TIMEOUT,
                "The route search took too long. Please try a shorter route."
        );
    }

    private ObjectNode toFeature(
            ResponsePath path,
            double x,
            double y,
            double effectiveX,
            double effectiveY,
            String label,
            boolean debugDetails
    ) {
        PointList points = path.getPoints();
        ObjectNode feature = mapper.createObjectNode();
        feature.put("type", "Feature");

        ObjectNode geometry = feature.putObject("geometry");
        geometry.put("type", "LineString");
        ArrayNode coordinates = geometry.putArray("coordinates");
        for (int i = 0; i < points.size(); i++) {
            ArrayNode coordinate = coordinates.addArray();
            coordinate.add(points.getLon(i));
            coordinate.add(points.getLat(i));
        }

        ObjectNode properties = feature.putObject("properties");
        SafeCyclingRouteStats stats = SafeCyclingRouteStats.from(path);
        properties.put("total_length_m", round(path.getDistance(), 1));
        properties.put("estimated_time_min", Math.round(path.getTime() / 60000.0));
        properties.put("num_segments", stats.segmentCount());
        properties.put("sum_adjusted_score", round(stats.sumAdjustedScore(), 3));
        properties.put("mean_score_per_segment", round(stats.meanScorePerSegment(), 6));
        properties.put("exposure_length_weighted", round(stats.exposureLengthWeighted(), 3));
        properties.put("mean_score_per_meter", round(stats.meanScorePerMeter(), 6));
        properties.put("safe_distance_share", round(stats.safeDistanceShare(), 6));
        properties.put("x", x);
        properties.put("y", y);
        properties.put("effective_x", effectiveX);
        properties.put("effective_y", effectiveY);
        properties.put("source", "graphhopper");
        if (label != null) {
            properties.put("label", label);
        }
        if (debugDetails) {
            properties.set("path_details", serializePathDetails(path.getPathDetails()));
        }
        return feature;
    }

    private ObjectNode serializePathDetails(Map<String, List<PathDetail>> pathDetails) {
        ObjectNode result = mapper.createObjectNode();
        for (String key : SafeCyclingRouteStats.DEBUG_PATH_DETAILS) {
            List<PathDetail> details = pathDetails.get(key);
            if (details == null || details.isEmpty()) {
                continue;
            }
            ArrayNode array = result.putArray(key);
            for (PathDetail detail : details) {
                ObjectNode item = array.addObject();
                item.put("first", detail.getFirst());
                item.put("last", detail.getLast());
                putPathDetailValue(item, detail.getValue());
            }
        }
        return result;
    }

    private void putPathDetailValue(ObjectNode item, Object value) {
        if (value == null) {
            item.putNull("value");
        } else if (value instanceof Boolean booleanValue) {
            item.put("value", booleanValue);
        } else if (value instanceof Integer integerValue) {
            item.put("value", integerValue);
        } else if (value instanceof Long longValue) {
            item.put("value", longValue);
        } else if (value instanceof Float floatValue) {
            item.put("value", floatValue);
        } else if (value instanceof Double doubleValue) {
            item.put("value", doubleValue);
        } else if (value instanceof Number numberValue) {
            item.put("value", numberValue.doubleValue());
        } else {
            item.put("value", String.valueOf(value));
        }
    }

    private double coordinate(JsonNode payload, String key, double maxAbs) {
        JsonNode value = payload.get(key);
        if (value == null || value.isNull()) {
            throw SafeCyclingApiException.invalidInput("Missing numeric field: " + key + ".");
        }
        if (!value.isNumber()) {
            throw SafeCyclingApiException.invalidInput("Field " + key + " must be a number.");
        }
        double number = value.doubleValue();
        if (!Double.isFinite(number) || number < -maxAbs || number > maxAbs) {
            throw SafeCyclingApiException.invalidInput(String.format(
                    Locale.ROOT,
                    "Field %s must be between %.0f and %.0f.",
                    key,
                    -maxAbs,
                    maxAbs
            ));
        }
        return number;
    }

    private double optionalNumber(JsonNode payload, String key, double defaultValue) {
        JsonNode value = payload.get(key);
        if (value == null || value.isNull()) {
            return defaultValue;
        }
        if (!value.isNumber()) {
            throw SafeCyclingApiException.invalidInput("Field " + key + " must be a number between 0 and 1.");
        }
        return value.doubleValue();
    }

    static double effectiveXForRouting(double x, double y) {
        if (Math.abs(y - 1.0) < EPS && x >= 0.0 - EPS && x < SAFEST_X_TIE_BREAKER) {
            return SAFEST_X_TIE_BREAKER;
        }
        return x;
    }

    private double round(double value, int places) {
        double factor = Math.pow(10.0, places);
        return Math.round(value * factor) / factor;
    }

    private static ThreadFactory daemonThreadFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    record RouteQuery(
            double startLat,
            double startLon,
            double endLat,
            double endLon,
            double x,
            double y,
            boolean debugDetails
    ) {
    }

    record Preset(String label, double x, double y) {
    }
}
