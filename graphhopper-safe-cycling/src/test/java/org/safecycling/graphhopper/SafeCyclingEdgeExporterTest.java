package org.safecycling.graphhopper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.graphhopper.routing.ev.BooleanEncodedValue;
import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.ev.DecimalEncodedValueImpl;
import com.graphhopper.routing.ev.IntEncodedValue;
import com.graphhopper.routing.ev.IntEncodedValueImpl;
import com.graphhopper.routing.ev.SimpleBooleanEncodedValue;
import com.graphhopper.search.KVStorage;
import com.graphhopper.util.EdgeIteratorState;
import com.graphhopper.util.PointList;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeCyclingEdgeExporterTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SafeCyclingEdgeExporter.EncodedValues encodedValues = encodedValues();
    private final SafeCyclingEdgeExporter.ExportOptions options =
            new SafeCyclingEdgeExporter.ExportOptions(
                    Path.of("ignored.geojsonl"),
                    "hamburg-260411-safe-cycling-v1",
                    "hamburg"
            );

    @Test
    void writesForwardAndReverseFeaturesWithDirectionalProperties() throws Exception {
        TestEdge edge = new TestEdge()
                .edgeId(77)
                .edgeKeys(154, 155)
                .nodes(10, 20)
                .distance(42.3)
                .name("Example Street")
                .geometry(pointList(53.0, 10.0, 54.0, 11.0))
                .osmWayIds("123", "456")
                .bool(SafeCyclingEdgeExporter.BIKE_ACCESS, true, true)
                .decimal(SafeCyclingEdgeExporter.BIKE_AVERAGE_SPEED, 12.0, 8.0)
                .decimal(SafeCyclingEncodedValues.ADJUSTED_SCORE, 0.37, 0.8)
                .decimal(SafeCyclingEncodedValues.MAXSPEED_SCORE, 0.12, 0.22)
                .decimal(SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED, 0.8, 0.4)
                .decimal(SafeCyclingEncodedValues.CROSSING_LENGTH_M, 0.0, 5.0)
                .decimal(SafeCyclingEncodedValues.CROSSING_SCORE, 0.37, 0.9)
                .decimal(SafeCyclingEncodedValues.CROSSING_SCORE_DELTA, 0.0, 0.1)
                .integer(SafeCyclingEncodedValues.CROSSING_NODE_COUNT, 0, 2)
                .bool(SafeCyclingEncodedValues.SEPARATED_LANE, true, false)
                .bool(SafeCyclingEncodedValues.CYCLE_LANE, false, true)
                .bool(SafeCyclingEncodedValues.HAS_PARKING, true, false)
                .bool(SafeCyclingEncodedValues.IS_CROSSING, false, true);

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        SafeCyclingEdgeExporter.EdgeFeatureCounts counts;
        try (com.fasterxml.jackson.core.JsonGenerator generator =
                     new com.fasterxml.jackson.core.JsonFactory().createGenerator(output)) {
            counts = SafeCyclingEdgeExporter.writeAccessibleFeatures(
                    generator,
                    edge.proxy(),
                    encodedValues,
                    options
            );
        }

        assertEquals(2, counts.featuresWritten());
        assertEquals(1, counts.forwardFeatures());
        assertEquals(1, counts.reverseFeatures());
        List<JsonNode> features = parseGeoJsonLines(output);

        JsonNode forward = features.get(0);
        assertEquals("hamburg-260411-safe-cycling-v1:77:fwd", forward.path("id").asText());
        assertEquals(10.0, forward.path("geometry").path("coordinates").get(0).get(0).asDouble(), 1e-9);
        assertEquals(53.0, forward.path("geometry").path("coordinates").get(0).get(1).asDouble(), 1e-9);
        assertEquals("fwd", forward.path("properties").path("direction").asText());
        assertEquals(154, forward.path("properties").path("edge_key").asInt());
        assertEquals(10, forward.path("properties").path("base_node").asInt());
        assertEquals(20, forward.path("properties").path("adj_node").asInt());
        assertEquals("123", forward.path("properties").path("osm_way_id").asText());
        assertEquals(0.37, forward.path("properties").path("adjusted_score").asDouble(), 1e-9);
        assertEquals("separated", forward.path("properties").path("lane_type").asText());
        assertTrue(forward.path("properties").path("has_parking").asBoolean());

        JsonNode reverse = features.get(1);
        assertEquals("hamburg-260411-safe-cycling-v1:77:rev", reverse.path("id").asText());
        assertEquals(11.0, reverse.path("geometry").path("coordinates").get(0).get(0).asDouble(), 1e-9);
        assertEquals(54.0, reverse.path("geometry").path("coordinates").get(0).get(1).asDouble(), 1e-9);
        assertEquals("rev", reverse.path("properties").path("direction").asText());
        assertEquals(155, reverse.path("properties").path("edge_key").asInt());
        assertEquals(20, reverse.path("properties").path("base_node").asInt());
        assertEquals(10, reverse.path("properties").path("adj_node").asInt());
        assertEquals("456", reverse.path("properties").path("osm_way_id").asText());
        assertEquals(0.8, reverse.path("properties").path("adjusted_score").asDouble(), 1e-9);
        assertEquals("cycle", reverse.path("properties").path("lane_type").asText());
        assertTrue(reverse.path("properties").path("is_crossing").asBoolean());
    }

    @Test
    void writesOnlyAccessibleDirection() throws Exception {
        TestEdge edge = baseEdge()
                .bool(SafeCyclingEdgeExporter.BIKE_ACCESS, false, true);
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        SafeCyclingEdgeExporter.EdgeFeatureCounts counts;
        try (com.fasterxml.jackson.core.JsonGenerator generator =
                     new com.fasterxml.jackson.core.JsonFactory().createGenerator(output)) {
            counts = SafeCyclingEdgeExporter.writeAccessibleFeatures(
                    generator,
                    edge.proxy(),
                    encodedValues,
                    options
            );
        }

        assertEquals(1, counts.featuresWritten());
        assertEquals(0, counts.forwardFeatures());
        assertEquals(1, counts.reverseFeatures());
        assertEquals("rev", parseGeoJsonLines(output).get(0).path("properties").path("direction").asText());
    }

    @Test
    void skipsEdgesWithoutBikeAccess() throws Exception {
        TestEdge edge = baseEdge()
                .bool(SafeCyclingEdgeExporter.BIKE_ACCESS, false, false);
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        SafeCyclingEdgeExporter.EdgeFeatureCounts counts;
        try (com.fasterxml.jackson.core.JsonGenerator generator =
                     new com.fasterxml.jackson.core.JsonFactory().createGenerator(output)) {
            counts = SafeCyclingEdgeExporter.writeAccessibleFeatures(
                    generator,
                    edge.proxy(),
                    encodedValues,
                    options
            );
        }

        assertEquals(0, counts.featuresWritten());
        assertEquals(1, counts.skippedNoBikeAccess());
        assertEquals("", output.toString());
    }

    @Test
    void derivesLaneTypeByPriority() {
        assertEquals("independent", SafeCyclingEdgeExporter.laneType(flags(true, true, true, true, true, true, true)));
        assertEquals("separated", SafeCyclingEdgeExporter.laneType(flags(false, true, true, true, true, true, true)));
        assertEquals("cycle", SafeCyclingEdgeExporter.laneType(flags(false, false, true, true, true, true, true)));
        assertEquals("safety", SafeCyclingEdgeExporter.laneType(flags(false, false, false, true, true, true, true)));
        assertEquals("push", SafeCyclingEdgeExporter.laneType(flags(false, false, false, false, true, true, true)));
        assertEquals("shared", SafeCyclingEdgeExporter.laneType(flags(false, false, false, false, false, false, true)));
        assertEquals("banned", SafeCyclingEdgeExporter.laneType(flags(false, false, false, false, false, true, false)));
        assertEquals("none", SafeCyclingEdgeExporter.laneType(flags(false, false, false, false, false, false, false)));
    }

    private TestEdge baseEdge() {
        return new TestEdge()
                .edgeId(1)
                .edgeKeys(2, 3)
                .nodes(4, 5)
                .distance(12.0)
                .name("Base Street")
                .geometry(pointList(53.0, 10.0, 53.1, 10.1))
                .decimal(SafeCyclingEdgeExporter.BIKE_AVERAGE_SPEED, 12.0, 12.0)
                .decimal(SafeCyclingEncodedValues.ADJUSTED_SCORE, 0.2, 0.3)
                .decimal(SafeCyclingEncodedValues.MAXSPEED_SCORE, 0.1, 0.1)
                .decimal(SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED, 0.5, 0.5)
                .decimal(SafeCyclingEncodedValues.CROSSING_LENGTH_M, 0.0, 0.0)
                .decimal(SafeCyclingEncodedValues.CROSSING_SCORE, 0.2, 0.3)
                .decimal(SafeCyclingEncodedValues.CROSSING_SCORE_DELTA, 0.0, 0.0)
                .integer(SafeCyclingEncodedValues.CROSSING_NODE_COUNT, 0, 0);
    }

    private SafeCyclingEdgeExporter.LaneFlags flags(
            boolean independent,
            boolean separated,
            boolean cycle,
            boolean safety,
            boolean push,
            boolean banned,
            boolean shared
    ) {
        return new SafeCyclingEdgeExporter.LaneFlags(
                independent,
                separated,
                cycle,
                safety,
                push,
                banned,
                shared,
                false,
                false
        );
    }

    private List<JsonNode> parseGeoJsonLines(ByteArrayOutputStream output) throws Exception {
        return output.toString().lines()
                .filter(line -> !line.isBlank())
                .map(line -> {
                    try {
                        return MAPPER.readTree(line);
                    } catch (Exception e) {
                        throw new IllegalArgumentException(e);
                    }
                })
                .toList();
    }

    private PointList pointList(double... latLonPairs) {
        PointList pointList = new PointList(latLonPairs.length / 2, false);
        for (int i = 0; i < latLonPairs.length; i += 2) {
            pointList.add(latLonPairs[i], latLonPairs[i + 1]);
        }
        return pointList;
    }

    private SafeCyclingEdgeExporter.EncodedValues encodedValues() {
        return new SafeCyclingEdgeExporter.EncodedValues(
                bool(SafeCyclingEdgeExporter.BIKE_ACCESS),
                decimal(SafeCyclingEdgeExporter.BIKE_AVERAGE_SPEED),
                decimal(SafeCyclingEncodedValues.ADJUSTED_SCORE),
                decimal(SafeCyclingEncodedValues.MAXSPEED_SCORE),
                decimal(SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED),
                decimal(SafeCyclingEncodedValues.CROSSING_LENGTH_M),
                decimal(SafeCyclingEncodedValues.CROSSING_SCORE),
                decimal(SafeCyclingEncodedValues.CROSSING_SCORE_DELTA),
                integer(SafeCyclingEncodedValues.CROSSING_NODE_COUNT),
                bool(SafeCyclingEncodedValues.INDEPENDENT_LANE),
                bool(SafeCyclingEncodedValues.SEPARATED_LANE),
                bool(SafeCyclingEncodedValues.CYCLE_LANE),
                bool(SafeCyclingEncodedValues.SAFETY_LANE),
                bool(SafeCyclingEncodedValues.PUSH_LANE),
                bool(SafeCyclingEncodedValues.BANNED_LANE),
                bool(SafeCyclingEncodedValues.SHARED_LANE),
                bool(SafeCyclingEncodedValues.HAS_PARKING),
                bool(SafeCyclingEncodedValues.IS_CROSSING)
        );
    }

    private BooleanEncodedValue bool(String name) {
        return new SimpleBooleanEncodedValue(name, true);
    }

    private DecimalEncodedValue decimal(String name) {
        return new DecimalEncodedValueImpl(name, 20, 0.000001, true);
    }

    private IntEncodedValue integer(String name) {
        return new IntEncodedValueImpl(name, 10, true);
    }

    private static final class TestEdge {
        private final Map<String, Object> forward = new HashMap<>();
        private final Map<String, Object> reverse = new HashMap<>();
        private final Map<String, KVStorage.KValue> keyValues = new HashMap<>();
        private int edgeId = 1;
        private int edgeKey = 2;
        private int reverseEdgeKey = 3;
        private int baseNode = 4;
        private int adjNode = 5;
        private double distance = 1.0;
        private String name = "";
        private PointList geometry = new PointList(0, false);

        TestEdge edgeId(int value) {
            edgeId = value;
            return this;
        }

        TestEdge edgeKeys(int forwardKey, int reverseKey) {
            edgeKey = forwardKey;
            reverseEdgeKey = reverseKey;
            return this;
        }

        TestEdge nodes(int base, int adj) {
            baseNode = base;
            adjNode = adj;
            return this;
        }

        TestEdge distance(double value) {
            distance = value;
            return this;
        }

        TestEdge name(String value) {
            name = value;
            return this;
        }

        TestEdge geometry(PointList value) {
            geometry = value;
            return this;
        }

        TestEdge osmWayIds(String forwardValue, String reverseValue) {
            keyValues.put("osm_way_id", new KVStorage.KValue(forwardValue, reverseValue));
            return this;
        }

        TestEdge bool(String name, boolean forwardValue, boolean reverseValue) {
            forward.put(name, forwardValue);
            reverse.put(name, reverseValue);
            return this;
        }

        TestEdge decimal(String name, double forwardValue, double reverseValue) {
            forward.put(name, forwardValue);
            reverse.put(name, reverseValue);
            return this;
        }

        TestEdge integer(String name, int forwardValue, int reverseValue) {
            forward.put(name, forwardValue);
            reverse.put(name, reverseValue);
            return this;
        }

        EdgeIteratorState proxy() {
            return (EdgeIteratorState) Proxy.newProxyInstance(
                    EdgeIteratorState.class.getClassLoader(),
                    new Class[]{EdgeIteratorState.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getEdge" -> edgeId;
                        case "getEdgeKey" -> edgeKey;
                        case "getReverseEdgeKey" -> reverseEdgeKey;
                        case "getBaseNode" -> baseNode;
                        case "getAdjNode" -> adjNode;
                        case "getDistance" -> distance;
                        case "getName" -> name;
                        case "fetchWayGeometry" -> geometry;
                        case "getKeyValues" -> keyValues;
                        case "get" -> value(args[0], false);
                        case "getReverse" -> value(args[0], true);
                        case "toString" -> "edge";
                        default -> defaultValue(method.getReturnType());
                    }
            );
        }

        private Object value(Object encodedValue, boolean reversed) {
            String name = encodedValueName(encodedValue);
            Object value = (reversed ? reverse : forward).get(name);
            if (value != null) {
                return value;
            }
            if (encodedValue instanceof BooleanEncodedValue) {
                return false;
            }
            if (encodedValue instanceof IntEncodedValue) {
                return 0;
            }
            if (encodedValue instanceof DecimalEncodedValue) {
                return 0.0;
            }
            return null;
        }

        private String encodedValueName(Object encodedValue) {
            if (encodedValue instanceof BooleanEncodedValue booleanEncodedValue) {
                return booleanEncodedValue.getName();
            }
            if (encodedValue instanceof DecimalEncodedValue decimalEncodedValue) {
                return decimalEncodedValue.getName();
            }
            if (encodedValue instanceof IntEncodedValue intEncodedValue) {
                return intEncodedValue.getName();
            }
            return "";
        }

        private Object defaultValue(Class<?> returnType) {
            if (returnType.equals(boolean.class)) {
                return false;
            }
            if (returnType.equals(int.class)) {
                return 0;
            }
            if (returnType.equals(long.class)) {
                return 0L;
            }
            if (returnType.equals(double.class)) {
                return 0.0;
            }
            return null;
        }
    }
}
