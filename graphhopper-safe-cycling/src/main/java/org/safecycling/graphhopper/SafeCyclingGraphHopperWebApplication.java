package org.safecycling.graphhopper;

import com.graphhopper.application.GraphHopperServerConfiguration;
import com.graphhopper.application.resources.RootResource;
import com.graphhopper.http.CORSFilter;
import com.graphhopper.http.GraphHopperBundle;
import com.graphhopper.http.health.GraphHopperHealthCheck;
import io.dropwizard.assets.AssetsBundle;
import io.dropwizard.core.Application;
import io.dropwizard.core.setup.Bootstrap;
import io.dropwizard.core.setup.Environment;
import io.dropwizard.lifecycle.Managed;
import jakarta.servlet.DispatcherType;

import java.util.EnumSet;

public final class SafeCyclingGraphHopperWebApplication
        extends Application<GraphHopperServerConfiguration> {
    public static void main(String[] args) throws Exception {
        new SafeCyclingGraphHopperWebApplication().run(args);
    }

    @Override
    public void initialize(Bootstrap<GraphHopperServerConfiguration> bootstrap) {
        new GraphHopperBundle().initialize(bootstrap);
        bootstrap.addBundle(new AssetsBundle("/com/graphhopper/maps/", "/maps/", "index.html"));
        bootstrap.addBundle(new AssetsBundle("/META-INF/resources/webjars", "/webjars/", null, "webjars"));
    }

    @Override
    public void run(GraphHopperServerConfiguration configuration, Environment environment) {
        SafeCyclingGraphHopperManaged managed =
                new SafeCyclingGraphHopperManaged(configuration.getGraphHopperConfiguration());
        environment.lifecycle().manage(managed);

        SafeCyclingApiSettings apiSettings = SafeCyclingApiSettings.from(
                configuration.getGraphHopperConfiguration(),
                managed.getGraphHopper().getRouterConfig()
        );
        SafeCyclingRouteApi routeApi = new SafeCyclingRouteApi(
                managed.getGraphHopper(),
                environment.getObjectMapper(),
                apiSettings
        );
        environment.lifecycle().manage(new Managed() {
            @Override
            public void stop() {
                routeApi.close();
            }
        });

        environment.jersey().register(new RootResource());
        environment.jersey().register(new SafeCyclingApiResource(routeApi));
        environment.healthChecks().register("graphhopper", new GraphHopperHealthCheck(managed.getGraphHopper()));
        environment.servlets()
                .addFilter("cors", CORSFilter.class)
                .addMappingForUrlPatterns(EnumSet.allOf(DispatcherType.class), false, "*");
    }
}
