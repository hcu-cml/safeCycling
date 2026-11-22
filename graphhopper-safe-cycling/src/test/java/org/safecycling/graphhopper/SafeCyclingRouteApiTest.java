package org.safecycling.graphhopper;

import com.fasterxml.jackson.databind.JsonNode;
import com.graphhopper.GHRequest;
import com.graphhopper.util.exceptions.ConnectionNotFoundException;
import com.graphhopper.util.exceptions.MaximumNodesExceededException;
import com.graphhopper.util.exceptions.PointDistanceExceededException;
import com.graphhopper.util.exceptions.PointNotFoundException;
import com.graphhopper.util.exceptions.PointOutOfBoundsException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.safecycling.graphhopper.RouteApiTestSupport.HAMBURG_POINTS;
import static org.safecycling.graphhopper.RouteApiTestSupport.MAPPER;
import static org.safecycling.graphhopper.RouteApiTestSupport.MUNICH_HAMBURG_POINTS;
import static org.safecycling.graphhopper.RouteApiTestSupport.api;
import static org.safecycling.graphhopper.RouteApiTestSupport.body;
import static org.safecycling.graphhopper.RouteApiTestSupport.errorResponse;
import static org.safecycling.graphhopper.RouteApiTestSupport.okResponse;
import static org.safecycling.graphhopper.RouteApiTestSupport.settings;

class SafeCyclingRouteApiTest {
    @Test
    void appliesSmallLengthTieBreakerForPureSafestRouting() {
        assertEquals(0.005, SafeCyclingRouteApi.effectiveXForRouting(0.0, 1.0));
        assertEquals(0.005, SafeCyclingRouteApi.effectiveXForRouting(0.001, 1.0));
    }

    @Test
    void leavesOtherSliderRegionsUnchanged() {
        assertEquals(0.01, SafeCyclingRouteApi.effectiveXForRouting(0.01, 1.0));
        assertEquals(0.0, SafeCyclingRouteApi.effectiveXForRouting(0.0, 0.99));
        assertEquals(1.0, SafeCyclingRouteApi.effectiveXForRouting(1.0, 1.0));
    }

    @Test
    void routeKeepsSuccessResponseShapeAndSendsSliderHints() {
        List<GHRequest> requests = new CopyOnWriteArrayList<>();
        SafeCyclingRouteApi api = api(request -> {
            requests.add(request);
            return okResponse();
        });

        SafeCyclingRouteApi.ApiResult result = api.routeRequest(body("\"x\":0,\"y\":1"));

        assertEquals(200, result.status());
        JsonNode feature = result.body();
        assertEquals("Feature", feature.path("type").asText());
        assertEquals("LineString", feature.path("geometry").path("type").asText());
        assertEquals(9.9584, feature.path("geometry").path("coordinates").path(0).path(0).asDouble(), 1e-9);
        assertEquals(53.6018, feature.path("geometry").path("coordinates").path(0).path(1).asDouble(), 1e-9);
        assertEquals(
                List.of("total_length_m", "estimated_time_min", "num_segments", "sum_adjusted_score",
                        "mean_score_per_segment", "exposure_length_weighted", "mean_score_per_meter",
                        "safe_distance_share", "x", "y", "effective_x", "effective_y", "source"),
                fieldNames(feature.path("properties"))
        );
        assertEquals(8886.1, feature.path("properties").path("total_length_m").asDouble());
        assertEquals(0.0, feature.path("properties").path("x").asDouble());
        assertEquals(0.005, feature.path("properties").path("effective_x").asDouble());

        GHRequest request = requests.get(0);
        assertEquals("safe_cycling", request.getProfile());
        assertEquals(0.005, request.getHints().getDouble(SafeCyclingWeightingFactory.X_HINT, -1), 0.0);
        assertEquals(1.0, request.getHints().getDouble(SafeCyclingWeightingFactory.Y_HINT, -1), 0.0);
        assertFalse(request.getHints().getBool("instructions", true));
    }

    @Test
    void defaultsToBalancedSliderPosition() {
        List<GHRequest> requests = new CopyOnWriteArrayList<>();
        SafeCyclingRouteApi api = api(request -> {
            requests.add(request);
            return okResponse();
        });

        SafeCyclingRouteApi.ApiResult result = api.routeRequest(body("\"x\":null"));

        assertEquals(200, result.status());
        assertEquals(1.0, result.body().path("properties").path("x").asDouble());
        assertEquals(1.0, result.body().path("properties").path("y").asDouble());
        assertEquals(1.0, requests.get(0).getHints().getDouble(SafeCyclingWeightingFactory.Y_HINT, -1), 0.0);
    }

    @Test
    void acceptsSliderPositionsOnBothSegments() {
        SafeCyclingRouteApi api = api(request -> okResponse());
        for (String slider : List.of(
                "\"x\":1,\"y\":0", "\"x\":1,\"y\":1", "\"x\":0,\"y\":1", "\"x\":1,\"y\":0.3",
                "\"x\":0.7,\"y\":1", "\"x\":1.0000000005,\"y\":0.5", "\"x\":0.25,\"y\":0.9999999995"
        )) {
            assertEquals(200, api.routeRequest(body(slider)).status(), slider);
        }
    }

    @Test
    void rejectsInvalidInputWithoutSearching() {
        AtomicInteger calls = new AtomicInteger();
        SafeCyclingRouteApi api = api(request -> {
            calls.incrementAndGet();
            return okResponse();
        });
        List<String> bodies = List.of(
                "",
                "   ",
                "{",
                "{\"start_lat\":",
                "[]",
                "42",
                "null",
                "{\"start_lon\":9.9,\"end_lat\":53.5,\"end_lon\":10.0}",
                "{\"start_lat\":\"53.6\",\"start_lon\":9.9,\"end_lat\":53.5,\"end_lon\":10.0}",
                "{\"start_lat\":91,\"start_lon\":9.9,\"end_lat\":53.5,\"end_lon\":10.0}",
                "{\"start_lat\":-90.5,\"start_lon\":9.9,\"end_lat\":53.5,\"end_lon\":10.0}",
                "{\"start_lat\":53.6,\"start_lon\":180.5,\"end_lat\":53.5,\"end_lon\":10.0}",
                "{\"start_lat\":53.6,\"start_lon\":9.9,\"end_lat\":53.5,\"end_lon\":-181}",
                "{\"start_lat\":1e400,\"start_lon\":9.9,\"end_lat\":53.5,\"end_lon\":10.0}",
                body("\"x\":2,\"y\":1"),
                body("\"x\":1,\"y\":-0.1"),
                body("\"x\":1,\"y\":1.5"),
                body("\"x\":0.5,\"y\":0.5"),
                body("\"x\":0,\"y\":0"),
                body("\"x\":\"abc\",\"y\":1"),
                body("\"x\":1e400,\"y\":1"),
                body("\"x\":1,\"y\":true"),
                body("\"debug_details\":\"yes\"")
        );

        for (String invalid : bodies) {
            SafeCyclingRouteApi.ApiResult result = api.routeRequest(invalid);
            assertEquals(400, result.status(), invalid);
            assertEquals("invalid_input", result.body().path("code").asText(), invalid);
            assertFalse(result.body().path("message").asText().isBlank(), invalid);
            assertFalse(result.body().has("point"), invalid);
        }
        assertEquals(400, api.compareRequest("{\"start_lat\":91,\"start_lon\":9.9,\"end_lat\":53.5,\"end_lon\":10.0}")
                .status());
        assertEquals(0, calls.get());
    }

    @Test
    void rejectsTooLongRoutesBeforeSearching() {
        AtomicInteger calls = new AtomicInteger();
        SafeCyclingRouteApi api = api(request -> {
            calls.incrementAndGet();
            return okResponse();
        });

        SafeCyclingRouteApi.ApiResult route = api.routeRequest("{" + MUNICH_HAMBURG_POINTS + ",\"x\":1,\"y\":1}");
        SafeCyclingRouteApi.ApiResult compare = api.compareRequest("{" + MUNICH_HAMBURG_POINTS + "}");

        assertEquals(422, route.status());
        assertEquals("route_too_long", route.body().path("code").asText());
        assertTrue(route.body().path("message").asText().contains("300 km"));
        assertEquals(422, compare.status());
        assertEquals("route_too_long", compare.body().path("code").asText());
        assertEquals(0, calls.get());
    }

    @Test
    void mapsGraphHopperErrorsToContractCodes() {
        assertError(new PointNotFoundException("Cannot find point 0: 54.5,7.0", 0), 422, "point_not_found", "start");
        assertError(new PointNotFoundException("Cannot find point 1: 54.5,7.0", 1), 422, "point_not_found", "end");
        assertError(new PointOutOfBoundsException("Point 1 is out of bounds", 1), 422, "point_not_found", "end");
        assertError(new ConnectionNotFoundException("Connection between locations not found", Map.of()),
                404, "no_route", null);
        assertError(new MaximumNodesExceededException("No path found due to maximum nodes exceeded 15000000",
                15_000_000), 504, "timeout", null);
        assertError(new PointDistanceExceededException("Point 1 is too far from Point 0", Map.of()),
                422, "route_too_long", null);
        assertError(new IllegalArgumentException("secret internal detail"), 500, "internal_error", null);
    }

    @Test
    void reportsTimeoutWhenGraphHopperStopsAtTheTimeLimit() {
        SafeCyclingRouteApi api = new SafeCyclingRouteApi(request -> {
            sleep(60);
            return errorResponse(new ConnectionNotFoundException("Connection between locations not found", Map.of()));
        }, MAPPER, settings(4, 100, 30));

        SafeCyclingRouteApi.ApiResult result = api.routeRequest(body("\"x\":1,\"y\":1"));

        assertEquals(504, result.status());
        assertEquals("timeout", result.body().path("code").asText());
    }

    @Test
    void hidesUnexpectedExceptionText() {
        SafeCyclingRouteApi api = api(request -> {
            throw new IllegalStateException("db password hunter2");
        });

        SafeCyclingRouteApi.ApiResult route = api.routeRequest(body(""));
        SafeCyclingRouteApi.ApiResult compare = api.compareRequest(body(""));

        for (SafeCyclingRouteApi.ApiResult result : List.of(route, compare)) {
            assertEquals(500, result.status());
            assertEquals("internal_error", result.body().path("code").asText());
            assertEquals(SafeCyclingApiException.INTERNAL_ERROR_MESSAGE, result.body().path("message").asText());
            assertFalse(result.body().toString().contains("hunter2"));
        }
        assertEquals(4, api.limiter().availablePermits());
    }

    @Test
    void compareRunsThePresetsInParallel() {
        CyclicBarrier allPresetsRunning = new CyclicBarrier(3);
        Set<String> threads = ConcurrentHashMap.newKeySet();
        List<double[]> sliders = Collections.synchronizedList(new ArrayList<>());
        SafeCyclingRouteApi api = api(request -> {
            threads.add(Thread.currentThread().getName());
            sliders.add(new double[]{
                    request.getHints().getDouble(SafeCyclingWeightingFactory.X_HINT, -1),
                    request.getHints().getDouble(SafeCyclingWeightingFactory.Y_HINT, -1)
            });
            try {
                // Only passes if all three presets are being routed at the same time.
                allPresetsRunning.await(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("presets did not run in parallel", e);
            }
            return okResponse();
        });

        SafeCyclingRouteApi.ApiResult result = api.compareRequest("{" + HAMBURG_POINTS + ",\"x\":0.5,\"y\":0.5}");

        assertEquals(200, result.status(), result.body().toString());
        assertEquals("FeatureCollection", result.body().path("type").asText());
        JsonNode features = result.body().path("features");
        assertEquals(3, features.size());
        assertEquals("fastest", features.path(0).path("properties").path("label").asText());
        assertEquals("balanced", features.path(1).path("properties").path("label").asText());
        assertEquals("safest", features.path(2).path("properties").path("label").asText());
        assertEquals(1.0, features.path(0).path("properties").path("x").asDouble());
        assertEquals(0.0, features.path(0).path("properties").path("y").asDouble());
        assertEquals(0.0, features.path(2).path("properties").path("x").asDouble());
        assertEquals(0.005, features.path(2).path("properties").path("effective_x").asDouble());
        assertEquals(3, threads.size());
        assertTrue(threads.stream().allMatch(name -> name.startsWith("safe-cycling-compare-")));
        assertEquals(3, sliders.size());
        assertEquals(4, api.limiter().availablePermits());
    }

    @Test
    void compareFailsAsAWholeWhenOnePresetFails() {
        SafeCyclingRouteApi noRoute = api(request -> isSafest(request)
                ? errorResponse(new ConnectionNotFoundException("Connection between locations not found", Map.of()))
                : okResponse());
        SafeCyclingRouteApi noPoint = api(request -> isSafest(request)
                ? errorResponse(new PointNotFoundException("Cannot find point 1", 1))
                : okResponse());

        SafeCyclingRouteApi.ApiResult noRouteResult = noRoute.compareRequest(body(""));
        SafeCyclingRouteApi.ApiResult noPointResult = noPoint.compareRequest(body(""));

        assertEquals(404, noRouteResult.status());
        assertEquals("no_route", noRouteResult.body().path("code").asText());
        assertEquals(422, noPointResult.status());
        assertEquals("point_not_found", noPointResult.body().path("code").asText());
        assertEquals("end", noPointResult.body().path("point").asText());
        assertEquals(4, noRoute.limiter().availablePermits());
    }

    @Test
    void compareStillWorksWithASingleSearchSlot() {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        SafeCyclingRouteApi api = new SafeCyclingRouteApi(request -> {
            maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
            sleep(20);
            running.decrementAndGet();
            return okResponse();
        }, MAPPER, settings(1, 100, 20_000));

        SafeCyclingRouteApi.ApiResult result = api.compareRequest(body(""));

        assertEquals(200, result.status());
        assertEquals(3, result.body().path("features").size());
        assertEquals(1, maxRunning.get());
    }

    @Test
    void answersBusyWhenAllSearchSlotsAreTaken() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SafeCyclingRouteApi api = new SafeCyclingRouteApi(request -> {
            entered.countDown();
            await(release);
            return okResponse();
        }, MAPPER, settings(1, 50, 20_000));
        List<SafeCyclingRouteApi.ApiResult> first = new CopyOnWriteArrayList<>();
        Thread blocking = new Thread(() -> first.add(api.routeRequest(body(""))));
        blocking.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        SafeCyclingRouteApi.ApiResult busyRoute = api.routeRequest(body(""));
        SafeCyclingRouteApi.ApiResult busyCompare = api.compareRequest(body(""));
        release.countDown();
        blocking.join(5_000);

        assertEquals(503, busyRoute.status());
        assertEquals("busy", busyRoute.body().path("code").asText());
        assertEquals(503, busyCompare.status());
        assertEquals("busy", busyCompare.body().path("code").asText());
        assertEquals(200, first.get(0).status());
        assertEquals(1, api.limiter().availablePermits());
    }

    @Test
    void compareNeedsThreeFreeSlots() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        SafeCyclingRouteApi api = new SafeCyclingRouteApi(request -> {
            if (request.getHints().getDouble(SafeCyclingWeightingFactory.Y_HINT, -1) == 0.3) {
                entered.countDown();
                await(release);
            }
            return okResponse();
        }, MAPPER, settings(3, 50, 20_000));
        Thread blocking = new Thread(() -> api.routeRequest(body("\"x\":1,\"y\":0.3")));
        blocking.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        SafeCyclingRouteApi.ApiResult compare = api.compareRequest(body(""));
        SafeCyclingRouteApi.ApiResult route = api.routeRequest(body(""));
        release.countDown();
        blocking.join(5_000);

        assertEquals(503, compare.status());
        assertEquals(200, route.status());
        assertEquals(200, api.compareRequest(body("")).status());
    }

    private static void assertError(Throwable ghError, int status, String code, String point) {
        SafeCyclingRouteApi api = api(request -> errorResponse(ghError));

        SafeCyclingRouteApi.ApiResult result = api.routeRequest(body(""));

        assertEquals(status, result.status(), ghError.toString());
        assertEquals(code, result.body().path("code").asText(), ghError.toString());
        if (point == null) {
            assertFalse(result.body().has("point"), ghError.toString());
        } else {
            assertEquals(point, result.body().path("point").asText());
        }
        assertFalse(result.body().toString().contains("com.graphhopper"), result.body().toString());
        assertFalse(result.body().toString().contains("secret"), result.body().toString());
        assertEquals(4, api.limiter().availablePermits());
    }

    private static boolean isSafest(GHRequest request) {
        return request.getHints().getDouble(SafeCyclingWeightingFactory.X_HINT, -1) < 0.01;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        Iterator<String> iterator = node.fieldNames();
        iterator.forEachRemaining(names::add);
        return names;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
