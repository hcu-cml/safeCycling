package org.safecycling.graphhopper;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.graphhopper.routing.ev.BooleanEncodedValue;
import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.ev.IntEncodedValue;
import com.graphhopper.routing.util.AllEdgesIterator;
import com.graphhopper.routing.util.EncodingManager;
import com.graphhopper.search.KVStorage;
import com.graphhopper.storage.BaseGraph;
import com.graphhopper.util.EdgeIteratorState;
import com.graphhopper.util.FetchMode;
import com.graphhopper.util.PointList;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

public final class SafeCyclingEdgeExporter {
    static final String BIKE_ACCESS = "bike_access";
    static final String BIKE_AVERAGE_SPEED = "bike_average_speed";

    private SafeCyclingEdgeExporter() {
    }

    public static ExportSummary export(SafeCyclingGraphHopper hopper, ExportOptions options) throws IOException {
        Objects.requireNonNull(hopper, "hopper");
        Objects.requireNonNull(options, "options");
        EncodedValues encodedValues = EncodedValues.from(hopper.getEncodingManager());

        Path parent = options.output().toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        try (OutputStream output = Files.newOutputStream(options.output())) {
            return export(hopper.getBaseGraph(), encodedValues, options, output);
        }
    }

    static ExportSummary export(
            BaseGraph graph,
            EncodedValues encodedValues,
            ExportOptions options,
            OutputStream output
    ) throws IOException {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(encodedValues, "encodedValues");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(output, "output");

        JsonFactory factory = new JsonFactory();
        long edgesSeen = 0;
        long featuresWritten = 0;
        long forwardFeatures = 0;
        long reverseFeatures = 0;
        long skippedNoBikeAccess = 0;
        long skippedInvalidGeometry = 0;

        try (JsonGenerator generator = factory.createGenerator(output)) {
            AllEdgesIterator edges = graph.getAllEdges();
            while (edges.next()) {
                edgesSeen += 1;
                EdgeFeatureCounts edgeCounts = writeAccessibleFeatures(generator, edges, encodedValues, options);
                featuresWritten += edgeCounts.featuresWritten();
                forwardFeatures += edgeCounts.forwardFeatures();
                reverseFeatures += edgeCounts.reverseFeatures();
                skippedNoBikeAccess += edgeCounts.skippedNoBikeAccess();
                skippedInvalidGeometry += edgeCounts.skippedInvalidGeometry();
            }
        }

        return new ExportSummary(
                edgesSeen,
                featuresWritten,
                forwardFeatures,
                reverseFeatures,
                skippedNoBikeAccess,
                skippedInvalidGeometry
        );
    }

    static EdgeFeatureCounts writeAccessibleFeatures(
            JsonGenerator generator,
            EdgeIteratorState edge,
            EncodedValues encodedValues,
            ExportOptions options
    ) throws IOException {
        boolean forwardAccess = edge.get(encodedValues.bikeAccess());
        boolean reverseAccess = edge.getReverse(encodedValues.bikeAccess());
        if (!forwardAccess && !reverseAccess) {
            return new EdgeFeatureCounts(0, 0, 0, 1, 0);
        }

        long featuresWritten = 0;
        long forwardFeatures = 0;
        long reverseFeatures = 0;
        long skippedInvalidGeometry = 0;

        if (forwardAccess) {
            if (writeFeature(generator, edge, Direction.FWD, encodedValues, options)) {
                featuresWritten += 1;
                forwardFeatures += 1;
            } else {
                skippedInvalidGeometry += 1;
            }
        }
        if (reverseAccess) {
            if (writeFeature(generator, edge, Direction.REV, encodedValues, options)) {
                featuresWritten += 1;
                reverseFeatures += 1;
            } else {
                skippedInvalidGeometry += 1;
            }
        }
        return new EdgeFeatureCounts(featuresWritten, forwardFeatures, reverseFeatures, 0, skippedInvalidGeometry);
    }

    static boolean writeFeature(
            JsonGenerator generator,
            EdgeIteratorState edge,
            Direction direction,
            EncodedValues encodedValues,
            ExportOptions options
    ) throws IOException {
        PointList geometry = edge.fetchWayGeometry(FetchMode.ALL);
        if (geometry.size() < 2) {
            return false;
        }

        generator.writeStartObject();
        generator.writeStringField("type", "Feature");
        generator.writeStringField("id", featureId(options.datasetId(), edge.getEdge(), direction));

        generator.writeObjectFieldStart("geometry");
        generator.writeStringField("type", "LineString");
        generator.writeArrayFieldStart("coordinates");
        writeCoordinates(generator, geometry, direction);
        generator.writeEndArray();
        generator.writeEndObject();

        generator.writeObjectFieldStart("properties");
        writeProperties(generator, edge, direction, encodedValues, options);
        generator.writeEndObject();

        generator.writeEndObject();
        generator.writeRaw('\n');
        return true;
    }

    static String laneType(LaneFlags flags) {
        if (flags.independentLane()) {
            return "independent";
        }
        if (flags.separatedLane()) {
            return "separated";
        }
        if (flags.cycleLane()) {
            return "cycle";
        }
        if (flags.safetyLane()) {
            return "safety";
        }
        if (flags.pushLane()) {
            return "push";
        }
        if (flags.sharedLane()) {
            return "shared";
        }
        if (flags.bannedLane()) {
            return "banned";
        }
        return "none";
    }

    private static void writeCoordinates(
            JsonGenerator generator,
            PointList geometry,
            Direction direction
    ) throws IOException {
        if (direction == Direction.FWD) {
            for (int i = 0; i < geometry.size(); i++) {
                writeCoordinate(generator, geometry, i);
            }
            return;
        }

        for (int i = geometry.size() - 1; i >= 0; i--) {
            writeCoordinate(generator, geometry, i);
        }
    }

    private static void writeCoordinate(JsonGenerator generator, PointList geometry, int index) throws IOException {
        generator.writeStartArray();
        generator.writeNumber(geometry.getLon(index));
        generator.writeNumber(geometry.getLat(index));
        generator.writeEndArray();
    }

    private static void writeProperties(
            JsonGenerator generator,
            EdgeIteratorState edge,
            Direction direction,
            EncodedValues encodedValues,
            ExportOptions options
    ) throws IOException {
        LaneFlags flags = laneFlags(edge, direction, encodedValues);

        generator.writeStringField("dataset_id", options.datasetId());
        generator.writeStringField("scope", options.scope());
        generator.writeNumberField("edge_id", edge.getEdge());
        generator.writeNumberField("edge_key", direction == Direction.FWD ? edge.getEdgeKey() : edge.getReverseEdgeKey());
        generator.writeStringField("direction", direction.value());
        generator.writeNumberField("base_node", direction == Direction.FWD ? edge.getBaseNode() : edge.getAdjNode());
        generator.writeNumberField("adj_node", direction == Direction.FWD ? edge.getAdjNode() : edge.getBaseNode());
        generator.writeNumberField("distance_m", edge.getDistance());
        generator.writeStringField("name", edge.getName());
        Object osmWayId = osmWayId(edge, direction);
        if (osmWayId != null) {
            generator.writeObjectField("osm_way_id", osmWayId);
        }
        generator.writeBooleanField("bike_access", value(edge, direction, encodedValues.bikeAccess()));
        generator.writeNumberField("bike_average_speed", value(edge, direction, encodedValues.bikeAverageSpeed()));
        generator.writeNumberField("adjusted_score", value(edge, direction, encodedValues.adjustedScore()));
        generator.writeNumberField("maxspeed_score", value(edge, direction, encodedValues.maxspeedScore()));
        generator.writeNumberField("lane_score_normalized", value(edge, direction, encodedValues.laneScoreNormalized()));
        generator.writeNumberField("crossing_length_m", value(edge, direction, encodedValues.crossingLength()));
        generator.writeNumberField("crossing_score", value(edge, direction, encodedValues.crossingScore()));
        generator.writeNumberField("crossing_score_delta", value(edge, direction, encodedValues.crossingScoreDelta()));
        generator.writeNumberField("crossing_node_count", value(edge, direction, encodedValues.crossingNodeCount()));
        generator.writeBooleanField("independent_lane", flags.independentLane());
        generator.writeBooleanField("separated_lane", flags.separatedLane());
        generator.writeBooleanField("cycle_lane", flags.cycleLane());
        generator.writeBooleanField("safety_lane", flags.safetyLane());
        generator.writeBooleanField("push_lane", flags.pushLane());
        generator.writeBooleanField("banned_lane", flags.bannedLane());
        generator.writeBooleanField("shared_lane", flags.sharedLane());
        generator.writeBooleanField("has_parking", flags.hasParking());
        generator.writeBooleanField("is_crossing", flags.isCrossing());
        generator.writeStringField("lane_type", laneType(flags));
    }

    private static LaneFlags laneFlags(
            EdgeIteratorState edge,
            Direction direction,
            EncodedValues encodedValues
    ) {
        return new LaneFlags(
                value(edge, direction, encodedValues.independentLane()),
                value(edge, direction, encodedValues.separatedLane()),
                value(edge, direction, encodedValues.cycleLane()),
                value(edge, direction, encodedValues.safetyLane()),
                value(edge, direction, encodedValues.pushLane()),
                value(edge, direction, encodedValues.bannedLane()),
                value(edge, direction, encodedValues.sharedLane()),
                value(edge, direction, encodedValues.hasParking()),
                value(edge, direction, encodedValues.isCrossing())
        );
    }

    private static boolean value(EdgeIteratorState edge, Direction direction, BooleanEncodedValue encodedValue) {
        return direction == Direction.FWD ? edge.get(encodedValue) : edge.getReverse(encodedValue);
    }

    private static int value(EdgeIteratorState edge, Direction direction, IntEncodedValue encodedValue) {
        return direction == Direction.FWD ? edge.get(encodedValue) : edge.getReverse(encodedValue);
    }

    private static double value(EdgeIteratorState edge, Direction direction, DecimalEncodedValue encodedValue) {
        return direction == Direction.FWD ? edge.get(encodedValue) : edge.getReverse(encodedValue);
    }

    private static Object osmWayId(EdgeIteratorState edge, Direction direction) {
        Map<String, KVStorage.KValue> values = edge.getKeyValues();
        if (values == null || values.isEmpty()) {
            return null;
        }
        for (String key : List.of("osm_way_id", "osm_id", "way_id")) {
            KVStorage.KValue value = values.get(key);
            if (value == null) {
                continue;
            }
            Object directionalValue = direction == Direction.FWD ? value.getFwd() : value.getBwd();
            if (directionalValue instanceof Number || directionalValue instanceof String) {
                return directionalValue;
            }
        }
        return null;
    }

    private static String featureId(String datasetId, int edgeId, Direction direction) {
        return String.format(Locale.ROOT, "%s:%d:%s", datasetId, edgeId, direction.value());
    }

    enum Direction {
        FWD("fwd"),
        REV("rev");

        private final String value;

        Direction(String value) {
            this.value = value;
        }

        String value() {
            return value;
        }
    }

    public record ExportOptions(
            Path output,
            String datasetId,
            String scope
    ) {
        public ExportOptions {
            Objects.requireNonNull(output, "output");
            if (datasetId == null || datasetId.isBlank()) {
                throw new IllegalArgumentException("datasetId must not be blank");
            }
            if (scope == null || scope.isBlank()) {
                throw new IllegalArgumentException("scope must not be blank");
            }
        }
    }

    public record ExportSummary(
            long edgesSeen,
            long featuresWritten,
            long forwardFeatures,
            long reverseFeatures,
            long skippedNoBikeAccess,
            long skippedInvalidGeometry
    ) {
    }

    record EdgeFeatureCounts(
            long featuresWritten,
            long forwardFeatures,
            long reverseFeatures,
            long skippedNoBikeAccess,
            long skippedInvalidGeometry
    ) {
    }

    record LaneFlags(
            boolean independentLane,
            boolean separatedLane,
            boolean cycleLane,
            boolean safetyLane,
            boolean pushLane,
            boolean bannedLane,
            boolean sharedLane,
            boolean hasParking,
            boolean isCrossing
    ) {
    }

    record EncodedValues(
            BooleanEncodedValue bikeAccess,
            DecimalEncodedValue bikeAverageSpeed,
            DecimalEncodedValue adjustedScore,
            DecimalEncodedValue maxspeedScore,
            DecimalEncodedValue laneScoreNormalized,
            DecimalEncodedValue crossingLength,
            DecimalEncodedValue crossingScore,
            DecimalEncodedValue crossingScoreDelta,
            IntEncodedValue crossingNodeCount,
            BooleanEncodedValue independentLane,
            BooleanEncodedValue separatedLane,
            BooleanEncodedValue cycleLane,
            BooleanEncodedValue safetyLane,
            BooleanEncodedValue pushLane,
            BooleanEncodedValue bannedLane,
            BooleanEncodedValue sharedLane,
            BooleanEncodedValue hasParking,
            BooleanEncodedValue isCrossing
    ) {
        static EncodedValues from(EncodingManager encodingManager) {
            require(encodingManager, BIKE_ACCESS);
            require(encodingManager, BIKE_AVERAGE_SPEED);
            require(encodingManager, SafeCyclingEncodedValues.ADJUSTED_SCORE);
            require(encodingManager, SafeCyclingEncodedValues.MAXSPEED_SCORE);
            require(encodingManager, SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED);
            require(encodingManager, SafeCyclingEncodedValues.CROSSING_LENGTH_M);
            require(encodingManager, SafeCyclingEncodedValues.CROSSING_SCORE);
            require(encodingManager, SafeCyclingEncodedValues.CROSSING_SCORE_DELTA);
            require(encodingManager, SafeCyclingEncodedValues.CROSSING_NODE_COUNT);
            require(encodingManager, SafeCyclingEncodedValues.INDEPENDENT_LANE);
            require(encodingManager, SafeCyclingEncodedValues.SEPARATED_LANE);
            require(encodingManager, SafeCyclingEncodedValues.CYCLE_LANE);
            require(encodingManager, SafeCyclingEncodedValues.SAFETY_LANE);
            require(encodingManager, SafeCyclingEncodedValues.PUSH_LANE);
            require(encodingManager, SafeCyclingEncodedValues.BANNED_LANE);
            require(encodingManager, SafeCyclingEncodedValues.SHARED_LANE);
            require(encodingManager, SafeCyclingEncodedValues.HAS_PARKING);
            require(encodingManager, SafeCyclingEncodedValues.IS_CROSSING);

            return new EncodedValues(
                    encodingManager.getBooleanEncodedValue(BIKE_ACCESS),
                    encodingManager.getDecimalEncodedValue(BIKE_AVERAGE_SPEED),
                    encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.ADJUSTED_SCORE),
                    encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.MAXSPEED_SCORE),
                    encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED),
                    encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_LENGTH_M),
                    encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_SCORE),
                    encodingManager.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_SCORE_DELTA),
                    encodingManager.getIntEncodedValue(SafeCyclingEncodedValues.CROSSING_NODE_COUNT),
                    encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.INDEPENDENT_LANE),
                    encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.SEPARATED_LANE),
                    encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.CYCLE_LANE),
                    encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.SAFETY_LANE),
                    encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.PUSH_LANE),
                    encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.BANNED_LANE),
                    encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.SHARED_LANE),
                    encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.HAS_PARKING),
                    encodingManager.getBooleanEncodedValue(SafeCyclingEncodedValues.IS_CROSSING)
            );
        }

        private static void require(EncodingManager encodingManager, String name) {
            if (!encodingManager.hasEncodedValue(name)) {
                throw new IllegalStateException("Missing required encoded value: " + name);
            }
        }
    }
}
