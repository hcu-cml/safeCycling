package org.safecycling.graphhopper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.graphhopper.GHRequest;
import com.graphhopper.GHResponse;
import com.graphhopper.GraphHopperConfig;
import com.graphhopper.ResponsePath;
import com.graphhopper.application.GraphHopperServerConfiguration;
import com.graphhopper.config.Profile;
import com.graphhopper.routing.ev.DefaultImportRegistry;
import com.graphhopper.util.PointList;
import com.graphhopper.util.shapes.GHPoint;
import io.dropwizard.configuration.ConfigurationException;
import io.dropwizard.configuration.FileConfigurationSourceProvider;
import io.dropwizard.configuration.YamlConfigurationFactory;
import io.dropwizard.jackson.Jackson;
import io.dropwizard.validation.BaseValidator;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class SafeCyclingGraphHopperCli {
    private static final String PROFILE = "safe_cycling";
    private static final String DEFAULT_ENCODED_VALUES = String.join(
            ",",
            "bike_access",
            "bike_average_speed",
            "bike_priority",
            SafeCyclingEncodedValues.ADJUSTED_SCORE
    );

    private SafeCyclingGraphHopperCli() {
    }

    public static void main(String[] args) {
        Map<String, String> options = CliOptions.parse(args);
        SafeCyclingGraphHopper hopper = createHopper(options);
        String graphLocation = options.getOrDefault(
                "graph-cache",
                options.getOrDefault("config", "unknown")
        );
        try {
            hopper.importOrLoad();
            if (options.containsKey("from-lat")) {
                route(hopper, options);
            } else {
                System.out.printf(
                        Locale.ROOT,
                        "import_ok graph_cache=%s nodes=%d edges=%d%n",
                        graphLocation,
                        hopper.getBaseGraph().getNodes(),
                        hopper.getBaseGraph().getEdges()
                );
            }
        } finally {
            hopper.close();
        }
    }

    private static SafeCyclingGraphHopper createHopper(Map<String, String> options) {
        String config = options.get("config");
        if (config != null && !config.isBlank()) {
            try {
                return createHopper(loadGraphHopperConfig(Path.of(config)));
            } catch (IOException | ConfigurationException exception) {
                throw new IllegalStateException("Failed to load GraphHopper config: " + config, exception);
            }
        }

        Path osm = Path.of(required(options, "osm"));
        Path graphCache = Path.of(required(options, "graph-cache"));
        Path coefficients = Path.of(options.getOrDefault(
                "coefficients",
                "config/graphhopper/safe_cycling_coefficients.json"
        ));
        double laneNormalizationMax = Double.parseDouble(options.getOrDefault("lane-normalization-max", "8.0"));
        return createHopper(osm, graphCache, coefficients, laneNormalizationMax);
    }

    public static SafeCyclingGraphHopper createHopper(
            Path osm,
            Path graphCache,
            Path coefficients,
            double laneNormalizationMax
    ) {
        GraphHopperConfig config = new GraphHopperConfig()
                .setProfiles(List.of(new Profile(PROFILE).setWeighting("custom")))
                .putObject("datareader.file", osm.toString())
                .putObject("graph.location", graphCache.toString())
                .putObject("graph.encoded_values", DEFAULT_ENCODED_VALUES)
                .putObject(SafeCyclingImportRegistry.CONFIG_PATH_KEY, coefficients.toString())
                .putObject(SafeCyclingImportRegistry.LANE_NORMALIZATION_MAX_KEY, laneNormalizationMax)
                .putObject("import.osm.ignored_highways", "construction,proposed,abandoned,raceway")
                .putObject("prepare.ch.enabled", false)
                .putObject("prepare.lm.enabled", false);
        return createHopper(config);
    }

    public static SafeCyclingGraphHopper createHopper(GraphHopperConfig config) {
        Path coefficients = Path.of(config.getString(
                SafeCyclingImportRegistry.CONFIG_PATH_KEY,
                "config/graphhopper/safe_cycling_coefficients.json"
        ));
        SafeCyclingGraphHopper hopper = new SafeCyclingGraphHopper();
        hopper.setImportRegistry(new SafeCyclingImportRegistry(new DefaultImportRegistry(), coefficients));
        hopper.setEncodedValuesString(config.getString("graph.encoded_values", DEFAULT_ENCODED_VALUES));
        hopper.setStoreOnFlush(true);
        hopper.getRouterConfig().setSimplifyResponse(false);
        hopper.init(config);
        return hopper;
    }

    public static GraphHopperConfig loadGraphHopperConfig(Path configPath) throws IOException, ConfigurationException {
        ObjectMapper mapper = Jackson.newObjectMapper(new YAMLFactory());
        YamlConfigurationFactory<GraphHopperServerConfiguration> factory = new YamlConfigurationFactory<>(
                GraphHopperServerConfiguration.class,
                BaseValidator.newValidator(),
                mapper,
                "dw"
        );
        GraphHopperServerConfiguration configuration = factory.build(
                new FileConfigurationSourceProvider(),
                configPath.toString()
        );
        return configuration.getGraphHopperConfiguration();
    }

    private static void route(SafeCyclingGraphHopper hopper, Map<String, String> options) {
        double fromLat = Double.parseDouble(required(options, "from-lat"));
        double fromLon = Double.parseDouble(required(options, "from-lon"));
        double toLat = Double.parseDouble(required(options, "to-lat"));
        double toLon = Double.parseDouble(required(options, "to-lon"));
        double x = Double.parseDouble(options.getOrDefault("x", String.valueOf(SafeCyclingWeightingFormula.DEFAULT_X)));
        double y = Double.parseDouble(options.getOrDefault("y", String.valueOf(SafeCyclingWeightingFormula.DEFAULT_Y)));

        GHRequest request = new GHRequest(List.of(
                new GHPoint(fromLat, fromLon),
                new GHPoint(toLat, toLon)
        ))
                .setProfile(PROFILE)
                .putHint(SafeCyclingWeightingFactory.X_HINT, x)
                .putHint(SafeCyclingWeightingFactory.Y_HINT, y);
        GHResponse response = hopper.route(request);
        if (response.hasErrors()) {
            throw new IllegalStateException("Routing failed: " + response.getErrors());
        }
        ResponsePath best = response.getBest();
        System.out.printf(
                Locale.ROOT,
                "route_ok distance_m=%.1f time_ms=%d weight=%.6f points=%d%n",
                best.getDistance(),
                best.getTime(),
                best.getRouteWeight(),
                best.getPoints().size()
        );
        if (Boolean.parseBoolean(options.getOrDefault("print-points", "false"))) {
            printPoints(best.getPoints());
        }
    }

    private static void printPoints(PointList points) {
        for (int i = 0; i < points.size(); i++) {
            System.out.printf(Locale.ROOT, "%.7f,%.7f%n", points.getLat(i), points.getLon(i));
        }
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
}
