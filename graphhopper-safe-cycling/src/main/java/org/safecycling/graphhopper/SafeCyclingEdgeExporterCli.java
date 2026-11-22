package org.safecycling.graphhopper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class SafeCyclingEdgeExporterCli {
    private SafeCyclingEdgeExporterCli() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = CliOptions.parse(args);
        Path output = Path.of(required(options, "output"));
        String datasetId = required(options, "dataset-id");
        String scope = required(options, "scope");

        SafeCyclingGraphHopper hopper = createHopper(options);
        try {
            hopper.importOrLoad();
            SafeCyclingEdgeExporter.ExportSummary summary = SafeCyclingEdgeExporter.export(
                    hopper,
                    new SafeCyclingEdgeExporter.ExportOptions(output, datasetId, scope)
            );
            System.out.printf(
                    Locale.ROOT,
                    "export_ok dataset_id=%s edges_seen=%d features_written=%d forward=%d reverse=%d "
                            + "skipped_no_bike_access=%d skipped_invalid_geometry=%d output=%s%n",
                    datasetId,
                    summary.edgesSeen(),
                    summary.featuresWritten(),
                    summary.forwardFeatures(),
                    summary.reverseFeatures(),
                    summary.skippedNoBikeAccess(),
                    summary.skippedInvalidGeometry(),
                    output
            );
        } finally {
            hopper.close();
        }
    }

    private static SafeCyclingGraphHopper createHopper(Map<String, String> options) throws Exception {
        String config = options.get("config");
        if (config != null && !config.isBlank()) {
            return SafeCyclingGraphHopperCli.createHopper(
                    SafeCyclingGraphHopperCli.loadGraphHopperConfig(Path.of(config))
            );
        }

        Path osm = Path.of(required(options, "osm"));
        Path graphCache = Path.of(required(options, "graph-cache"));
        Path coefficients = Path.of(options.getOrDefault(
                "coefficients",
                "config/graphhopper/safe_cycling_coefficients.json"
        ));
        double laneNormalizationMax = Double.parseDouble(options.getOrDefault("lane-normalization-max", "8.0"));

        return SafeCyclingGraphHopperCli.createHopper(
                osm,
                graphCache,
                coefficients,
                laneNormalizationMax
        );
    }

    private static String required(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required --" + key);
        }
        return value;
    }

    private static final class CliOptions {
        private CliOptions() {
        }

        static Map<String, String> parse(String[] args) {
            Map<String, String> options = new LinkedHashMap<>();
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
}
