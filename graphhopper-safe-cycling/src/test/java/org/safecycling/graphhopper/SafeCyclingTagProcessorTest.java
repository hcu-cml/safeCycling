package org.safecycling.graphhopper;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeCyclingTagProcessorTest {
    private final SafeCyclingTagProcessor processor = new SafeCyclingTagProcessor();

    @Test
    void normalizesMaxspeedWidthAndLaneDefaults() {
        SafeCyclingEdgeAttributes attributes = processor.process(
                Map.of(
                        "highway", "residential",
                        "maxspeed", "30 mph",
                        "width", "600 cm",
                        "lanes", "0"
                ),
                false
        );

        assertEquals("residential", attributes.highway());
        assertEquals(48.2802, attributes.maxspeed(), 1e-4);
        assertEquals(6.0, attributes.width(), 1e-12);
        assertEquals(2.0, attributes.lanes(), 1e-12);
        assertEquals(0.482802, attributes.maxspeedScore(), 1e-6);
        assertEquals(0.25, attributes.laneScoreNormalized(), 1e-12);
    }

    @Test
    void supportsPerImportLaneNormalizationMaximum() {
        SafeCyclingTagProcessor bonnLikeProcessor = new SafeCyclingTagProcessor(6.0);

        SafeCyclingEdgeAttributes attributes = bonnLikeProcessor.process(
                Map.of("highway", "residential", "lanes", "3"),
                false
        );

        assertEquals(0.5, attributes.laneScoreNormalized(), 1e-12);
    }

    @Test
    void appliesDefaultSpeedsAndCapsImplausibleLanes() {
        SafeCyclingEdgeAttributes residential = processor.process(
                Map.of("highway", "residential", "lanes", "12"),
                false
        );
        SafeCyclingEdgeAttributes livingStreet = processor.process(
                Map.of("highway", "living_street", "maxspeed", "50"),
                false
        );
        SafeCyclingEdgeAttributes noneSpeed = processor.process(
                Map.of("highway", "primary", "maxspeed", "none"),
                false
        );

        assertEquals(50.0, residential.maxspeed(), 1e-12);
        assertEquals(1.0, residential.lanes(), 1e-12);
        assertEquals(7.0, livingStreet.maxspeed(), 1e-12);
        assertEquals(130.0, noneSpeed.maxspeed(), 1e-12);
    }

    @Test
    void capsImplausibleMaxspeedValuesFromCountryScaleOsm() {
        SafeCyclingEdgeAttributes attributes = processor.process(
                Map.of("highway", "residential", "maxspeed", "300000000"),
                false
        );

        assertEquals(130.0, attributes.maxspeed(), 1e-12);
        assertEquals(1.3, attributes.maxspeedScore(), 1e-12);
    }

    @Test
    void classifiesIndependentSeparatedAndParkingFlags() {
        SafeCyclingEdgeAttributes independent = processor.process(
                Map.of("highway", "cycleway", "parking:right", "street_side"),
                true
        );
        SafeCyclingEdgeAttributes separated = processor.process(
                Map.of("highway", "residential", "cycleway:right", "track"),
                false
        );

        assertTrue(independent.independentLane());
        assertTrue(independent.hasParking());
        assertTrue(independent.isCrossing());
        assertTrue(separated.separatedLane());
        assertFalse(separated.sharedLane());
    }

    @Test
    void mirrorsOverlappingCycleAndSafetyLaneFlags() {
        SafeCyclingEdgeAttributes attributes = processor.process(
                Map.of(
                        "highway", "residential",
                        "cycleway:right", "lane",
                        "cycleway:right:lane", "advisory"
                ),
                false
        );

        assertTrue(attributes.cycleLane());
        assertTrue(attributes.safetyLane());
        assertFalse(attributes.sharedLane());
    }

    @Test
    void classifiesPushBannedAndSharedFallbacks() {
        SafeCyclingEdgeAttributes push = processor.process(
                Map.of("highway", "footway"),
                false
        );
        SafeCyclingEdgeAttributes banned = processor.process(
                Map.of("highway", "residential", "bicycle", "no"),
                false
        );
        SafeCyclingEdgeAttributes shared = processor.process(
                Map.of("highway", "residential", "bicycle", "yes"),
                false
        );

        assertTrue(push.pushLane());
        assertTrue(banned.bannedLane());
        assertTrue(shared.sharedLane());
    }

    @Test
    void parsesGermanZoneAndImplicitMaxspeeds() {
        assertMaxspeed("DE:zone30", 30.0);
        assertMaxspeed("DE:zone:30", 30.0);
        assertMaxspeed("DE:zone20", 20.0);
        assertMaxspeed("DE:zone:20", 20.0);
        assertMaxspeed("de:Zone:10", 10.0);
        assertMaxspeed("DE:urban", 50.0);
        assertMaxspeed("DE:rural", 100.0);
        assertMaxspeed("DE:living_street", 7.0);
        assertMaxspeed("walk", 7.0);
        assertMaxspeed("DE:bicycle_road", 30.0);
    }

    @Test
    void keepsNoneHandlingForUnlimitedMaxspeeds() {
        assertMaxspeed("none", 130.0);
        assertMaxspeed("DE:motorway", 130.0);
        assertMaxspeed("None", 130.0);
    }

    @Test
    void parsesMaxspeedUnits() {
        assertMaxspeed("50", 50.0);
        assertMaxspeed("50 km/h", 50.0);
        assertMaxspeed("50km/h", 50.0);
        assertMaxspeed("50kmh", 50.0);
        assertMaxspeed("50 kmh", 50.0);
        assertMaxspeed("30 mph", 30.0 * 1.60934);
        assertMaxspeed("30mph", 30.0 * 1.60934);
        assertMaxspeed("'50'", 50.0);
    }

    @Test
    void takesTheMaximumOfMultiValueMaxspeeds() {
        assertMaxspeed("30;50", 50.0);
        assertMaxspeed("30,50", 50.0);
        assertMaxspeed("[30, 70]", 70.0);
        assertMaxspeed("DE:zone30;DE:urban", 50.0);
        assertMaxspeed("20 mph;30", 20.0 * 1.60934);
        assertMaxspeed("signals;30", 30.0);
        assertMaxspeed("none;50", 130.0);
    }

    @Test
    void treatsUnknownMaxspeedValuesLikeAMissingTag() {
        for (String unknown : new String[]{"signals", "variable", "DE:unknown", "AT:rural", "fast", "?"}) {
            for (String highway : new String[]{"tertiary", "residential", "secondary", "living_street"}) {
                SafeCyclingEdgeAttributes withUnknown = processor.process(
                        Map.of("highway", highway, "maxspeed", unknown),
                        false
                );
                SafeCyclingEdgeAttributes missing = processor.process(Map.of("highway", highway), false);

                assertEquals(missing.maxspeed(), withUnknown.maxspeed(), 1e-12, highway + " maxspeed=" + unknown);
                assertEquals(missing.maxspeedScore(), withUnknown.maxspeedScore(), 1e-12, unknown);
            }
        }
        assertEquals(0.0, processor.process(Map.of("highway", "tertiary", "maxspeed", "signals"), false).maxspeed());
        assertEquals(50.0, processor.process(Map.of("highway", "residential", "maxspeed", "variable"), false).maxspeed());
    }

    @Test
    void bicycleDismountIsAPushLaneOnEveryHighway() {
        for (String highway : new String[]{"footway", "path", "pedestrian", "cycleway", "residential", "primary"}) {
            SafeCyclingEdgeAttributes attributes = processor.process(
                    Map.of("highway", highway, "bicycle", "dismount"),
                    false
            );

            assertTrue(attributes.pushLane(), highway);
            assertFalse(attributes.sharedLane(), highway);
        }
    }

    @Test
    void pedestrianZonesArePushLanesUnlessCyclingIsAllowed() {
        assertTrue(processor.process(Map.of("highway", "pedestrian"), false).pushLane());
        assertTrue(processor.process(Map.of("highway", "pedestrian", "bicycle", "no"), false).pushLane());
        assertTrue(processor.process(Map.of("highway", "pedestrian", "bicycle", "dismount"), false).pushLane());

        for (String allowed : new String[]{"yes", "designated", "permissive"}) {
            SafeCyclingEdgeAttributes attributes = processor.process(
                    Map.of("highway", "pedestrian", "bicycle", allowed),
                    false
            );
            assertFalse(attributes.pushLane(), "bicycle=" + allowed);
        }
    }

    @Test
    void keepsAllowedBicycleValuesOffPushLanes() {
        assertFalse(processor.process(Map.of("highway", "footway", "bicycle", "yes"), false).pushLane());
        assertFalse(processor.process(Map.of("highway", "footway", "bicycle", "designated"), false).pushLane());
        assertFalse(processor.process(Map.of("highway", "path", "bicycle", "designated"), false).pushLane());
        assertFalse(processor.process(Map.of("highway", "cycleway"), false).pushLane());
        assertFalse(processor.process(Map.of("highway", "residential", "bicycle", "permissive"), false).pushLane());
        assertTrue(processor.process(Map.of("highway", "residential", "bicycle", "permissive"), false).sharedLane());
        assertTrue(processor.process(Map.of("highway", "footway", "bicycle", "designated"), false).independentLane());
    }

    private void assertMaxspeed(String rawMaxspeed, double expectedKmh) {
        SafeCyclingEdgeAttributes attributes = processor.process(
                Map.of("highway", "tertiary", "maxspeed", rawMaxspeed),
                false
        );

        assertEquals(expectedKmh, attributes.maxspeed(), 1e-9, "maxspeed=" + rawMaxspeed);
        assertEquals(expectedKmh / 100.0, attributes.maxspeedScore(), 1e-9, "maxspeed=" + rawMaxspeed);
    }

    @Test
    void classifiedFeaturesFeedExportedCoefficientScoring() throws Exception {
        SafeCyclingScoreConfig config = SafeCyclingScoreConfigLoader.load(Path.of(
                "..",
                "config",
                "graphhopper",
                "safe_cycling_coefficients.json"
        ));
        SafeCyclingScoreCalculator calculator = new SafeCyclingScoreCalculator(config);
        SafeCyclingEdgeAttributes attributes = processor.process(
                Map.of(
                        "highway", "residential",
                        "maxspeed", "50",
                        "lanes", "3",
                        "parking:right", "street_side",
                        "cycleway:right", "lane",
                        "cycleway:right:lane", "advisory"
                ),
                false
        );

        Double score = calculator.scoreEdge(attributes.features(), attributes.laneFlags());

        assertTrue(attributes.cycleLane());
        assertTrue(attributes.safetyLane());
        assertEquals(0.46063182670163516, score, 1e-12);
    }
}
