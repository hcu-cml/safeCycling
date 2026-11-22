package org.safecycling.graphhopper;

import com.graphhopper.reader.ReaderWay;
import com.graphhopper.routing.ev.BooleanEncodedValue;
import com.graphhopper.routing.ev.DecimalEncodedValue;
import com.graphhopper.routing.ev.EdgeIntAccess;
import com.graphhopper.routing.ev.EncodedValueLookup;
import com.graphhopper.routing.ev.IntEncodedValue;
import com.graphhopper.routing.util.parsers.TagParser;
import com.graphhopper.storage.IntsRef;

import java.util.LinkedHashMap;
import java.util.Map;

public final class SafeCyclingTagParser implements TagParser {
    private final SafeCyclingTagProcessor tagProcessor;
    private final SafeCyclingScoreCalculator scoreCalculator;
    private final SafeCyclingCrossingExposureCalculator crossingExposureCalculator;
    private final DecimalEncodedValue adjustedScoreEnc;
    private final DecimalEncodedValue maxspeedScoreEnc;
    private final DecimalEncodedValue laneScoreNormalizedEnc;
    private final DecimalEncodedValue crossingLengthEnc;
    private final DecimalEncodedValue crossingScoreEnc;
    private final DecimalEncodedValue crossingScoreDeltaEnc;
    private final IntEncodedValue crossingNodeCountEnc;
    private final BooleanEncodedValue independentLaneEnc;
    private final BooleanEncodedValue separatedLaneEnc;
    private final BooleanEncodedValue cycleLaneEnc;
    private final BooleanEncodedValue safetyLaneEnc;
    private final BooleanEncodedValue pushLaneEnc;
    private final BooleanEncodedValue bannedLaneEnc;
    private final BooleanEncodedValue sharedLaneEnc;
    private final BooleanEncodedValue hasParkingEnc;
    private final BooleanEncodedValue isCrossingEnc;

    public SafeCyclingTagParser(EncodedValueLookup lookup, SafeCyclingScoreConfig scoreConfig) {
        this(lookup, scoreConfig, 8.0);
    }

    public SafeCyclingTagParser(
            EncodedValueLookup lookup,
            SafeCyclingScoreConfig scoreConfig,
            double laneNormalizationMax
    ) {
        this(
                new SafeCyclingTagProcessor(laneNormalizationMax),
                new SafeCyclingScoreCalculator(scoreConfig),
                new SafeCyclingCrossingExposureCalculator(),
                lookup
        );
    }

    SafeCyclingTagParser(
            SafeCyclingTagProcessor tagProcessor,
            SafeCyclingScoreCalculator scoreCalculator,
            SafeCyclingCrossingExposureCalculator crossingExposureCalculator,
            EncodedValueLookup lookup
    ) {
        this.tagProcessor = tagProcessor;
        this.scoreCalculator = scoreCalculator;
        this.crossingExposureCalculator = crossingExposureCalculator;
        this.adjustedScoreEnc = lookup.getDecimalEncodedValue(SafeCyclingEncodedValues.ADJUSTED_SCORE);
        this.maxspeedScoreEnc = lookup.getDecimalEncodedValue(SafeCyclingEncodedValues.MAXSPEED_SCORE);
        this.laneScoreNormalizedEnc = lookup.getDecimalEncodedValue(SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED);
        this.crossingLengthEnc = lookup.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_LENGTH_M);
        this.crossingScoreEnc = lookup.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_SCORE);
        this.crossingScoreDeltaEnc = lookup.getDecimalEncodedValue(SafeCyclingEncodedValues.CROSSING_SCORE_DELTA);
        this.crossingNodeCountEnc = lookup.getIntEncodedValue(SafeCyclingEncodedValues.CROSSING_NODE_COUNT);
        this.independentLaneEnc = lookup.getBooleanEncodedValue(SafeCyclingEncodedValues.INDEPENDENT_LANE);
        this.separatedLaneEnc = lookup.getBooleanEncodedValue(SafeCyclingEncodedValues.SEPARATED_LANE);
        this.cycleLaneEnc = lookup.getBooleanEncodedValue(SafeCyclingEncodedValues.CYCLE_LANE);
        this.safetyLaneEnc = lookup.getBooleanEncodedValue(SafeCyclingEncodedValues.SAFETY_LANE);
        this.pushLaneEnc = lookup.getBooleanEncodedValue(SafeCyclingEncodedValues.PUSH_LANE);
        this.bannedLaneEnc = lookup.getBooleanEncodedValue(SafeCyclingEncodedValues.BANNED_LANE);
        this.sharedLaneEnc = lookup.getBooleanEncodedValue(SafeCyclingEncodedValues.SHARED_LANE);
        this.hasParkingEnc = lookup.getBooleanEncodedValue(SafeCyclingEncodedValues.HAS_PARKING);
        this.isCrossingEnc = lookup.getBooleanEncodedValue(SafeCyclingEncodedValues.IS_CROSSING);
    }

    @Override
    public void handleWayTags(int edgeId, EdgeIntAccess edgeIntAccess, ReaderWay way, IntsRef relationFlags) {
        Map<String, String> rawTags = stringTags(way.getTags());
        CrossingExposure crossingExposure = crossingExposureCalculator.calculate(way);
        storeDirection(edgeId, edgeIntAccess, rawTags, crossingExposure, false, TravelDirection.FORWARD);
        storeDirection(edgeId, edgeIntAccess, rawTags, crossingExposure, true, TravelDirection.REVERSE);
    }

    private void storeDirection(
            int edgeId,
            EdgeIntAccess edgeIntAccess,
            Map<String, String> rawTags,
            CrossingExposure crossingExposure,
            boolean reverse,
            TravelDirection direction
    ) {
        SafeCyclingEdgeAttributes attributes = tagProcessor.process(rawTags, false, direction);
        double baseScore = scoreOrDefault(scoreCalculator.scoreEdge(attributes.features(), attributes.laneFlags()));
        double crossingScore = crossingScore(attributes, baseScore, crossingExposure);
        double crossingScoreDelta = crossingScore - baseScore;

        adjustedScoreEnc.setDecimal(reverse, edgeId, edgeIntAccess, baseScore);
        maxspeedScoreEnc.setDecimal(reverse, edgeId, edgeIntAccess, attributes.maxspeedScore());
        laneScoreNormalizedEnc.setDecimal(reverse, edgeId, edgeIntAccess, attributes.laneScoreNormalized());
        crossingLengthEnc.setDecimal(reverse, edgeId, edgeIntAccess, crossingExposure.lengthMeters());
        crossingScoreEnc.setDecimal(reverse, edgeId, edgeIntAccess, crossingScore);
        crossingScoreDeltaEnc.setDecimal(reverse, edgeId, edgeIntAccess, crossingScoreDelta);
        crossingNodeCountEnc.setInt(reverse, edgeId, edgeIntAccess, crossingExposure.nodeCount());
        independentLaneEnc.setBool(reverse, edgeId, edgeIntAccess, attributes.independentLane());
        separatedLaneEnc.setBool(reverse, edgeId, edgeIntAccess, attributes.separatedLane());
        cycleLaneEnc.setBool(reverse, edgeId, edgeIntAccess, attributes.cycleLane());
        safetyLaneEnc.setBool(reverse, edgeId, edgeIntAccess, attributes.safetyLane());
        pushLaneEnc.setBool(reverse, edgeId, edgeIntAccess, attributes.pushLane());
        bannedLaneEnc.setBool(reverse, edgeId, edgeIntAccess, attributes.bannedLane());
        sharedLaneEnc.setBool(reverse, edgeId, edgeIntAccess, attributes.sharedLane());
        hasParkingEnc.setBool(reverse, edgeId, edgeIntAccess, attributes.hasParking());
        isCrossingEnc.setBool(reverse, edgeId, edgeIntAccess, crossingExposure.lengthMeters() > 0.0);
    }

    private double crossingScore(
            SafeCyclingEdgeAttributes attributes,
            double baseScore,
            CrossingExposure crossingExposure
    ) {
        if (crossingExposure.lengthMeters() <= 0.0) {
            return baseScore;
        }
        Map<String, Double> crossingFeatures = new LinkedHashMap<>(attributes.features());
        Map<String, Boolean> crossingLaneFlags = new LinkedHashMap<>(attributes.laneFlags());
        crossingFeatures.put("is_crossing", 1.0);
        crossingLaneFlags.put("is_crossing", true);
        return scoreOrDefault(scoreCalculator.scoreEdge(crossingFeatures, crossingLaneFlags));
    }

    private Map<String, String> stringTags(Map<String, Object> rawTags) {
        Map<String, String> tags = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawTags.entrySet()) {
            if (entry.getValue() != null) {
                tags.put(entry.getKey(), String.valueOf(entry.getValue()));
            }
        }
        return tags;
    }

    private double scoreOrDefault(Double score) {
        return score == null ? 1.0 : score;
    }
}
