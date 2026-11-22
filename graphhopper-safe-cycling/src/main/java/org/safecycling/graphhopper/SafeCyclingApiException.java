package org.safecycling.graphhopper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Error raised by the Safe Cycling HTTP API. Serialized as
 * {@code {"message": "...", "code": "...", "point": "start"|"end"}} (point is optional).
 */
public final class SafeCyclingApiException extends RuntimeException {
    public static final String INTERNAL_ERROR_MESSAGE = "Internal server error.";

    public enum Code {
        INVALID_INPUT("invalid_input", 400),
        POINT_NOT_FOUND("point_not_found", 422),
        ROUTE_TOO_LONG("route_too_long", 422),
        NO_ROUTE("no_route", 404),
        TIMEOUT("timeout", 504),
        BUSY("busy", 503),
        INTERNAL_ERROR("internal_error", 500);

        private final String wireName;
        private final int httpStatus;

        Code(String wireName, int httpStatus) {
            this.wireName = wireName;
            this.httpStatus = httpStatus;
        }

        public String wireName() {
            return wireName;
        }

        public int httpStatus() {
            return httpStatus;
        }
    }

    private final Code code;
    private final String point;

    public SafeCyclingApiException(Code code, String message) {
        this(code, message, null);
    }

    public SafeCyclingApiException(Code code, String message, String point) {
        super(message);
        this.code = code;
        this.point = point;
    }

    public Code code() {
        return code;
    }

    public String point() {
        return point;
    }

    public int httpStatus() {
        return code.httpStatus();
    }

    public ObjectNode toJson(ObjectMapper mapper) {
        ObjectNode body = mapper.createObjectNode();
        body.put("message", getMessage());
        body.put("code", code.wireName());
        if (point != null) {
            body.put("point", point);
        }
        return body;
    }

    static SafeCyclingApiException invalidInput(String message) {
        return new SafeCyclingApiException(Code.INVALID_INPUT, message);
    }

    static SafeCyclingApiException internalError() {
        return new SafeCyclingApiException(Code.INTERNAL_ERROR, INTERNAL_ERROR_MESSAGE);
    }
}
