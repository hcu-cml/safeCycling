package org.safecycling.graphhopper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SafeCyclingScoreConfigLoader {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private SafeCyclingScoreConfigLoader() {
    }

    /**
     * Loads a coefficient config and validates its clamp range against the score encoded values, so a config
     * that would overflow them fails before an import starts instead of in the middle of it.
     */
    public static SafeCyclingScoreConfig load(Path path) throws IOException {
        SafeCyclingScoreConfig config = parse(OBJECT_MAPPER.readTree(path.toFile()));
        SafeCyclingEncodingLimits.validateScoreConfig(config, path.toString());
        return config;
    }

    static SafeCyclingScoreConfig parse(JsonNode root) {
        return new SafeCyclingScoreConfig(
                root.path("version").asText("unknown"),
                readStringList(root.path("feature_order")),
                readStringList(root.path("lane_type_order")),
                readLaneModels(root.path("lane_models")),
                readDoubleMap(root.path("overrides")),
                readTermScaling(root.path("term_scaling")),
                root.path("clamp").path(0).asDouble(0.0),
                root.path("clamp").path(1).asDouble(1.0),
                root.hasNonNull("default_score") ? root.path("default_score").asDouble() : null
        );
    }

    private static Map<String, SafeCyclingCoefficientModel> readLaneModels(JsonNode node) {
        Map<String, SafeCyclingCoefficientModel> laneModels = new LinkedHashMap<>();
        node.fields().forEachRemaining(entry -> {
            JsonNode modelNode = entry.getValue();
            laneModels.put(
                    entry.getKey(),
                    new SafeCyclingCoefficientModel(
                            modelNode.path("intercept").asDouble(0.0),
                            readDoubleMap(modelNode.path("terms")),
                            readTermScaling(modelNode.path("term_scaling"))
                    )
            );
        });
        return laneModels;
    }

    private static List<String> readStringList(JsonNode node) {
        return OBJECT_MAPPER.convertValue(
                node,
                OBJECT_MAPPER.getTypeFactory().constructCollectionType(List.class, String.class)
        );
    }

    private static Map<String, Double> readDoubleMap(JsonNode node) {
        Map<String, Double> result = new LinkedHashMap<>();
        node.fields().forEachRemaining(entry -> result.put(entry.getKey(), entry.getValue().asDouble()));
        return result;
    }

    private static Map<String, SafeCyclingTermScaling> readTermScaling(JsonNode node) {
        if (!node.path("enabled").asBoolean(false)) {
            return Map.of();
        }

        Map<String, SafeCyclingTermScaling> result = new LinkedHashMap<>();
        JsonNode termsNode = node.path("terms");
        termsNode.fields().forEachRemaining(entry -> {
            JsonNode scalingNode = entry.getValue();
            result.put(
                    entry.getKey(),
                    new SafeCyclingTermScaling(
                            scalingNode.path("mean").asDouble(0.0),
                            scalingNode.path("scale").asDouble(1.0)
                    )
            );
        });
        return result;
    }
}
