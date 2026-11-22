package org.safecycling.graphhopper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;

public final class SafeCyclingGraphHopperHttpServer {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SafeCyclingRouteApi routeApi;

    public SafeCyclingGraphHopperHttpServer(SafeCyclingGraphHopper hopper) {
        this.routeApi = new SafeCyclingRouteApi(hopper, MAPPER);
    }

    public static void main(String[] args) throws IOException {
        Map<String, String> options = parseOptions(args);
        Path osm = Path.of(required(options, "osm"));
        Path graphCache = Path.of(required(options, "graph-cache"));
        Path coefficients = Path.of(options.getOrDefault(
                "coefficients",
                "config/graphhopper/safe_cycling_coefficients.json"
        ));
        double laneNormalizationMax = Double.parseDouble(options.getOrDefault("lane-normalization-max", "8.0"));
        int port = Integer.parseInt(options.getOrDefault("port", "8989"));

        SafeCyclingGraphHopper hopper = SafeCyclingGraphHopperCli.createHopper(
                osm,
                graphCache,
                coefficients,
                laneNormalizationMax
        );
        hopper.importOrLoad();

        SafeCyclingGraphHopperHttpServer app = new SafeCyclingGraphHopperHttpServer(hopper);
        String bindHost = options.getOrDefault("bind-host", "127.0.0.1");
        HttpServer server = HttpServer.create(new InetSocketAddress(bindHost, port), 0);
        server.createContext("/api/health", app::health);
        server.createContext("/api/route", app::route);
        server.createContext("/api/compare", app::compare);
        server.setExecutor(Executors.newFixedThreadPool(4));

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(0);
            hopper.close();
        }));

        server.start();
        System.out.printf(
                Locale.ROOT,
                "server_ok port=%d graph_cache=%s nodes=%d edges=%d%n",
                port,
                graphCache,
                hopper.getBaseGraph().getNodes(),
                hopper.getBaseGraph().getEdges()
        );
    }

    private void health(HttpExchange exchange) throws IOException {
        if (!"GET".equals(exchange.getRequestMethod())) {
            sendJson(exchange, 405, error("Method not allowed."));
            return;
        }
        sendJson(exchange, 200, routeApi.health());
    }

    private void route(HttpExchange exchange) throws IOException {
        if (!"POST".equals(exchange.getRequestMethod())) {
            sendJson(exchange, 405, error("Method not allowed."));
            return;
        }
        SafeCyclingRouteApi.ApiResult result = routeApi.routeRequest(readBody(exchange));
        sendJson(exchange, result.status(), result.body());
    }

    private void compare(HttpExchange exchange) throws IOException {
        if (!"POST".equals(exchange.getRequestMethod())) {
            sendJson(exchange, 405, error("Method not allowed."));
            return;
        }
        SafeCyclingRouteApi.ApiResult result = routeApi.compareRequest(readBody(exchange));
        sendJson(exchange, result.status(), result.body());
    }

    private String readBody(HttpExchange exchange) throws IOException {
        try (InputStream stream = exchange.getRequestBody()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void sendJson(HttpExchange exchange, int statusCode, JsonNode body) throws IOException {
        byte[] response = MAPPER.writeValueAsBytes(body);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(statusCode, response.length);
        try (OutputStream outputStream = exchange.getResponseBody()) {
            outputStream.write(response);
        }
    }

    private ObjectNode error(String message) {
        ObjectNode response = MAPPER.createObjectNode();
        response.put("message", message);
        response.put("code", "invalid_input");
        return response;
    }

    private static String required(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required --" + key);
        }
        return value;
    }

    private static Map<String, String> parseOptions(String[] args) {
        java.util.Map<String, String> options = new java.util.LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--")) {
                errors.add("Unexpected positional argument: " + arg);
                continue;
            }
            String key = arg.substring(2);
            if (key.isBlank()) {
                errors.add("Empty option name");
                continue;
            }
            if (i + 1 >= args.length || args[i + 1].startsWith("--")) {
                options.put(key, "true");
            } else {
                options.put(key, args[++i]);
            }
        }
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", errors));
        }
        return options;
    }

}
