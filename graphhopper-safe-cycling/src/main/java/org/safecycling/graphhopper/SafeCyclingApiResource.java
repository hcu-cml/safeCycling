package org.safecycling.graphhopper;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Safe Cycling HTTP API. Error responses use {@code {"message", "code", "point"?}} with
 * invalid_input=400, point_not_found=422, route_too_long=422, no_route=404, timeout=504, busy=503 and
 * internal_error=500. The body is read as a raw string so malformed JSON is reported as invalid_input
 * instead of Dropwizard's generic JSON error.
 */
@Path("/api")
@Produces(MediaType.APPLICATION_JSON)
public final class SafeCyclingApiResource {
    private final SafeCyclingRouteApi routeApi;

    public SafeCyclingApiResource(SafeCyclingRouteApi routeApi) {
        this.routeApi = routeApi;
    }

    @GET
    @Path("/health")
    public Response health() {
        return Response.ok(routeApi.health()).build();
    }

    @POST
    @Path("/route")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response route(String body) {
        return toResponse(routeApi.routeRequest(body));
    }

    @POST
    @Path("/compare")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response compare(String body) {
        return toResponse(routeApi.compareRequest(body));
    }

    private Response toResponse(SafeCyclingRouteApi.ApiResult result) {
        return Response.status(result.status()).type(MediaType.APPLICATION_JSON_TYPE).entity(result.body()).build();
    }
}
