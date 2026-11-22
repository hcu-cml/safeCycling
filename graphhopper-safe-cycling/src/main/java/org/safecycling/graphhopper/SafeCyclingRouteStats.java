package org.safecycling.graphhopper;

import com.graphhopper.ResponsePath;
import com.graphhopper.util.details.PathDetail;

import java.util.List;
import java.util.Map;

public record SafeCyclingRouteStats(
        double totalLengthMeters,
        int segmentCount,
        double sumAdjustedScore,
        double meanScorePerSegment,
        double exposureLengthWeighted,
        double meanScorePerMeter,
        double safeDistanceShare
) {
    public static final String DISTANCE = "distance";
    private static final double SAFE_THRESHOLD = 0.4;

    public static final List<String> PATH_DETAILS = List.of(
            DISTANCE,
            SafeCyclingEncodedValues.ADJUSTED_SCORE,
            SafeCyclingEncodedValues.CROSSING_LENGTH_M,
            SafeCyclingEncodedValues.CROSSING_SCORE,
            SafeCyclingEncodedValues.CROSSING_SCORE_DELTA
    );

    public static final List<String> DEBUG_PATH_DETAILS = List.of(
            DISTANCE,
            SafeCyclingEncodedValues.ADJUSTED_SCORE,
            SafeCyclingEncodedValues.INDEPENDENT_LANE,
            SafeCyclingEncodedValues.SEPARATED_LANE,
            SafeCyclingEncodedValues.CYCLE_LANE,
            SafeCyclingEncodedValues.SAFETY_LANE,
            SafeCyclingEncodedValues.PUSH_LANE,
            SafeCyclingEncodedValues.BANNED_LANE,
            SafeCyclingEncodedValues.SHARED_LANE,
            SafeCyclingEncodedValues.HAS_PARKING,
            SafeCyclingEncodedValues.IS_CROSSING,
            SafeCyclingEncodedValues.MAXSPEED_SCORE,
            SafeCyclingEncodedValues.LANE_SCORE_NORMALIZED,
            SafeCyclingEncodedValues.CROSSING_LENGTH_M,
            SafeCyclingEncodedValues.CROSSING_SCORE,
            SafeCyclingEncodedValues.CROSSING_SCORE_DELTA,
            SafeCyclingEncodedValues.CROSSING_NODE_COUNT
    );

    public static SafeCyclingRouteStats from(ResponsePath path) {
        return fromPathDetails(path.getPathDetails(), path.getDistance());
    }

    static SafeCyclingRouteStats fromPathDetails(
            Map<String, List<PathDetail>> details,
            double fallbackDistance
    ) {
        List<PathDetail> distanceDetails = details.get(DISTANCE);
        if (distanceDetails == null || distanceDetails.isEmpty()) {
            return empty(fallbackDistance);
        }

        double totalLength = 0.0;
        int segmentCount = 0;
        double sumAdjustedScore = 0.0;
        double exposure = 0.0;
        double safeLength = 0.0;

        for (PathDetail distanceDetail : distanceDetails) {
            double distance = asDouble(distanceDetail.getValue(), 0.0);
            if (distance <= 0.0) {
                continue;
            }

            double baseScore = valueAt(details, SafeCyclingEncodedValues.ADJUSTED_SCORE, distanceDetail, 1.0);
            double rawCrossingLength = valueAt(details, SafeCyclingEncodedValues.CROSSING_LENGTH_M, distanceDetail, 0.0);
            double crossingLength = Math.min(distance, Math.max(0.0, rawCrossingLength));
            double crossingScore = valueAt(
                    details,
                    SafeCyclingEncodedValues.CROSSING_SCORE,
                    distanceDetail,
                    baseScore
            );
            double crossingDelta = valueAt(
                    details,
                    SafeCyclingEncodedValues.CROSSING_SCORE_DELTA,
                    distanceDetail,
                    crossingScore - baseScore
            );
            if (missing(details, SafeCyclingEncodedValues.CROSSING_SCORE)) {
                crossingScore = baseScore + crossingDelta;
            }

            double nonCrossingLength = distance - crossingLength;
            double segmentExposure = baseScore * nonCrossingLength + crossingScore * crossingLength;
            double effectiveScore = segmentExposure / distance;

            totalLength += distance;
            segmentCount += 1;
            sumAdjustedScore += effectiveScore;
            exposure += segmentExposure;
            if (baseScore <= SAFE_THRESHOLD) {
                safeLength += nonCrossingLength;
            }
            if (crossingScore <= SAFE_THRESHOLD) {
                safeLength += crossingLength;
            }
        }

        double meanScorePerSegment = segmentCount == 0 ? 0.0 : sumAdjustedScore / segmentCount;
        double meanScorePerMeter = totalLength == 0.0 ? 0.0 : exposure / totalLength;
        double safeDistanceShare = totalLength == 0.0 ? 0.0 : safeLength / totalLength;
        return new SafeCyclingRouteStats(
                totalLength,
                segmentCount,
                sumAdjustedScore,
                meanScorePerSegment,
                exposure,
                meanScorePerMeter,
                safeDistanceShare
        );
    }

    private static SafeCyclingRouteStats empty(double fallbackDistance) {
        return new SafeCyclingRouteStats(
                fallbackDistance,
                0,
                0.0,
                0.0,
                0.0,
                0.0,
                0.0
        );
    }

    private static double valueAt(
            Map<String, List<PathDetail>> details,
            String key,
            PathDetail distanceDetail,
            double defaultValue
    ) {
        List<PathDetail> pathDetails = details.get(key);
        if (pathDetails == null || pathDetails.isEmpty()) {
            return defaultValue;
        }

        int first = distanceDetail.getFirst();
        int last = distanceDetail.getLast();
        for (PathDetail detail : pathDetails) {
            if (detail.getFirst() <= first && detail.getLast() >= last) {
                return asDouble(detail.getValue(), defaultValue);
            }
        }
        for (PathDetail detail : pathDetails) {
            if (detail.getFirst() <= first && detail.getLast() > first) {
                return asDouble(detail.getValue(), defaultValue);
            }
        }
        return defaultValue;
    }

    private static boolean missing(Map<String, List<PathDetail>> details, String key) {
        List<PathDetail> pathDetails = details.get(key);
        return pathDetails == null || pathDetails.isEmpty();
    }

    private static double asDouble(Object value, double defaultValue) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String stringValue) {
            try {
                return Double.parseDouble(stringValue);
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }
}
