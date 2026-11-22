package org.safecycling.graphhopper;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.graphhopper.util.exceptions.ConnectionNotFoundException;
import com.graphhopper.util.exceptions.MaximumNodesExceededException;
import com.graphhopper.util.exceptions.PointNotFoundException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.safecycling.graphhopper.RouteApiTestSupport.MAPPER;
import static org.safecycling.graphhopper.RouteApiTestSupport.MUNICH_HAMBURG_POINTS;
import static org.safecycling.graphhopper.RouteApiTestSupport.api;
import static org.safecycling.graphhopper.RouteApiTestSupport.body;
import static org.safecycling.graphhopper.RouteApiTestSupport.errorResponse;
import static org.safecycling.graphhopper.RouteApiTestSupport.okResponse;
import static org.safecycling.graphhopper.RouteApiTestSupport.settings;

class SafeCyclingApiResourceTest {
    @Test
    void returnsSuccessBodiesWithStatus200() {
        SafeCyclingApiResource resource = new SafeCyclingApiResource(api(request -> okResponse()));

        Response route = resource.route(body("\"x\":1,\"y\":1"));
        Response compare = resource.compare(body(""));
        Response health = resource.health();

        assertEquals(200, route.getStatus());
        assertEquals(MediaType.APPLICATION_JSON_TYPE, route.getMediaType());
        assertEquals("Feature", entity(route).path("type").asText());
        assertEquals(200, compare.getStatus());
        assertEquals(3, entity(compare).path("features").size());
        assertEquals(200, health.getStatus());
        assertEquals("ok", entity(health).path("status").asText());
    }

    @Test
    void mapsEveryErrorCodeToItsHttpStatus() {
        assertResponse(new SafeCyclingApiResource(api(request -> okResponse())).route("{\"start_lat\":"),
                400, "invalid_input", null);
        assertResponse(new SafeCyclingApiResource(api(request -> okResponse())).route(body("\"x\":0.5,\"y\":0.5")),
                400, "invalid_input", null);
        assertResponse(new SafeCyclingApiResource(api(request ->
                        errorResponse(new PointNotFoundException("Cannot find point 0", 0)))).route(body("")),
                422, "point_not_found", "start");
        assertResponse(new SafeCyclingApiResource(api(request ->
                        errorResponse(new PointNotFoundException("Cannot find point 1", 1)))).compare(body("")),
                422, "point_not_found", "end");
        assertResponse(new SafeCyclingApiResource(api(request -> okResponse()))
                        .route("{" + MUNICH_HAMBURG_POINTS + "}"),
                422, "route_too_long", null);
        assertResponse(new SafeCyclingApiResource(api(request -> errorResponse(
                        new ConnectionNotFoundException("Connection between locations not found", Map.of()))))
                        .route(body("")),
                404, "no_route", null);
        assertResponse(new SafeCyclingApiResource(api(request -> errorResponse(
                        new MaximumNodesExceededException("maximum nodes exceeded", 10)))).route(body("")),
                504, "timeout", null);
        assertResponse(new SafeCyclingApiResource(api(request -> {
                    throw new IllegalStateException("boom at com.graphhopper.Internal");
                })).route(body("")),
                500, "internal_error", null);

        SafeCyclingRouteApi busyApi = new SafeCyclingRouteApi(request -> okResponse(), MAPPER, settings(1, 0, 20_000));
        try (SafeCyclingSearchLimiter.Permit ignored = busyApi.limiter().acquire(1)) {
            assertResponse(new SafeCyclingApiResource(busyApi).route(body("")), 503, "busy", null);
            assertResponse(new SafeCyclingApiResource(busyApi).compare(body("")), 503, "busy", null);
        }
    }

    private static void assertResponse(Response response, int status, String code, String point) {
        ObjectNode entity = entity(response);
        assertEquals(status, response.getStatus(), entity.toString());
        assertEquals(MediaType.APPLICATION_JSON_TYPE, response.getMediaType());
        assertEquals(code, entity.path("code").asText(), entity.toString());
        assertFalse(entity.path("message").asText().isBlank());
        assertFalse(entity.has("error"));
        assertFalse(entity.toString().contains("com.graphhopper"), entity.toString());
        if (point == null) {
            assertFalse(entity.has("point"));
        } else {
            assertEquals(point, entity.path("point").asText());
        }
    }

    private static ObjectNode entity(Response response) {
        return (ObjectNode) response.getEntity();
    }
}
