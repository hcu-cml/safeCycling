package org.safecycling.graphhopper;

import com.graphhopper.GraphHopperConfig;
import com.graphhopper.application.GraphHopperServerConfiguration;
import com.graphhopper.config.Profile;
import io.dropwizard.configuration.FileConfigurationSourceProvider;
import io.dropwizard.configuration.YamlConfigurationFactory;
import io.dropwizard.core.server.DefaultServerFactory;
import io.dropwizard.core.setup.Bootstrap;
import io.dropwizard.jetty.HttpConnectorFactory;
import io.dropwizard.validation.BaseValidator;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Parses the Germany web config exactly like the Dropwizard application does. */
class SafeCyclingWebConfigTest {
    private static final Path GERMANY_WEB_CONFIG = Path.of("..", "config", "graphhopper", "safe-cycling-germany-web.yml");

    @Test
    void bindsBothConnectorsToLoopbackAndSetsSearchLimits() throws Exception {
        Bootstrap<GraphHopperServerConfiguration> bootstrap = new Bootstrap<>(new SafeCyclingGraphHopperWebApplication());
        new SafeCyclingGraphHopperWebApplication().initialize(bootstrap);
        GraphHopperServerConfiguration configuration = new YamlConfigurationFactory<>(
                GraphHopperServerConfiguration.class,
                BaseValidator.newValidator(),
                bootstrap.getObjectMapper(),
                "dw"
        ).build(new FileConfigurationSourceProvider(), GERMANY_WEB_CONFIG.toString());

        DefaultServerFactory server = (DefaultServerFactory) configuration.getServerFactory();
        HttpConnectorFactory application = (HttpConnectorFactory) server.getApplicationConnectors().get(0);
        HttpConnectorFactory admin = (HttpConnectorFactory) server.getAdminConnectors().get(0);
        assertEquals("127.0.0.1", application.getBindHost());
        assertEquals(8989, application.getPort());
        assertEquals("127.0.0.1", admin.getBindHost());
        assertEquals(8990, admin.getPort());
        assertEquals(32, server.getMaxThreads());

        GraphHopperConfig graphHopper = configuration.getGraphHopperConfiguration();
        assertEquals(50_000L, graphHopper.getLong("routing.timeout_ms", -1));
        assertEquals(1_000_000, graphHopper.getInt("routing.non_ch.max_waypoint_distance", -1));
        assertEquals(30_000_000, graphHopper.getInt("routing.max_visited_nodes", -1));
        assertEquals(4, graphHopper.getInt(SafeCyclingApiSettings.MAX_CONCURRENT_SEARCHES_KEY, -1));
        assertEquals(2000L, graphHopper.getLong(SafeCyclingApiSettings.BUSY_WAIT_MS_KEY, -1));
        // The stored graph cache must stay loadable: encoded values and profiles are unchanged.
        assertEquals(
                "bike_access,bike_average_speed,bike_priority,safe_cycling_adjusted_score",
                graphHopper.getString("graph.encoded_values", "")
        );
        List<Profile> profiles = graphHopper.getProfiles();
        assertEquals(1, profiles.size());
        assertEquals("safe_cycling", profiles.get(0).getName());
        assertEquals("custom", profiles.get(0).getWeighting());
    }

    @Test
    void cliConfigLoaderStillReadsTheGermanyConfig() throws Exception {
        GraphHopperConfig config = SafeCyclingGraphHopperCli.loadGraphHopperConfig(GERMANY_WEB_CONFIG);

        assertEquals(50_000L, config.getLong("routing.timeout_ms", -1));
        assertEquals("safe_cycling", config.getProfiles().get(0).getName());
    }
}
