package org.safecycling.graphhopper;

import com.graphhopper.reader.ReaderWay;
import com.graphhopper.util.PointList;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class SafeCyclingCrossingExposureCalculator {
    public static final String NODE_TAGS = "node_tags";
    public static final String POINT_LIST = "point_list";
    public static final String EDGE_DISTANCE = "edge_distance";
    public static final double BUFFER_RADIUS_METERS = 20.0;
    private static final double EARTH_RADIUS_METERS = 6_371_000.0;

    public CrossingExposure calculate(ReaderWay way) {
        List<Map<String, Object>> nodeTags = nodeTags(way);
        PointList pointList = way.getTag(POINT_LIST, null);
        if (nodeTags == null || pointList == null || pointList.isEmpty() || pointList.size() != nodeTags.size()) {
            return CrossingExposure.NONE;
        }

        double[] cumulativeDistances = cumulativeDistances(pointList);
        double geometryDistance = cumulativeDistances[cumulativeDistances.length - 1];
        double totalDistance = edgeDistance(way, geometryDistance);
        if (totalDistance <= 0.0) {
            return CrossingExposure.NONE;
        }
        double distanceScale = geometryDistance > 0.0 ? totalDistance / geometryDistance : 1.0;

        List<double[]> intervals = new ArrayList<>();
        int crossingNodeCount = 0;
        for (int i = 0; i < nodeTags.size(); i++) {
            if (isCrossingNode(nodeTags.get(i))) {
                crossingNodeCount += 1;
                double centerDistance = Math.min(totalDistance, cumulativeDistances[i] * distanceScale);
                intervals.add(new double[]{
                        Math.max(0.0, centerDistance - BUFFER_RADIUS_METERS),
                        Math.min(totalDistance, centerDistance + BUFFER_RADIUS_METERS)
                });
            }
        }

        if (intervals.isEmpty()) {
            return CrossingExposure.NONE;
        }
        return new CrossingExposure(mergeLength(intervals), crossingNodeCount);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> nodeTags(ReaderWay way) {
        Object rawNodeTags = way.getTags().get(NODE_TAGS);
        if (!(rawNodeTags instanceof List<?> rawList)) {
            return null;
        }

        List<Map<String, Object>> typedNodeTags = new ArrayList<>();
        for (Object item : rawList) {
            if (item instanceof Map<?, ?> map) {
                typedNodeTags.add((Map<String, Object>) map);
            } else {
                typedNodeTags.add(Map.of());
            }
        }
        return typedNodeTags;
    }

    private double[] cumulativeDistances(PointList pointList) {
        double[] cumulativeDistances = new double[pointList.size()];
        for (int i = 1; i < pointList.size(); i++) {
            cumulativeDistances[i] = cumulativeDistances[i - 1] + distanceMeters(
                    pointList.getLat(i - 1),
                    pointList.getLon(i - 1),
                    pointList.getLat(i),
                    pointList.getLon(i)
            );
        }
        return cumulativeDistances;
    }

    private double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        double lat1Rad = Math.toRadians(lat1);
        double lat2Rad = Math.toRadians(lat2);
        double deltaLat = Math.toRadians(lat2 - lat1);
        double deltaLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(deltaLat / 2.0) * Math.sin(deltaLat / 2.0)
                + Math.cos(lat1Rad) * Math.cos(lat2Rad)
                * Math.sin(deltaLon / 2.0) * Math.sin(deltaLon / 2.0);
        return EARTH_RADIUS_METERS * 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
    }

    private double edgeDistance(ReaderWay way, double geometryDistance) {
        Number edgeDistance = way.getTag(EDGE_DISTANCE, null);
        if (edgeDistance == null || edgeDistance.doubleValue() <= 0.0) {
            return geometryDistance;
        }
        return edgeDistance.doubleValue();
    }

    private double mergeLength(List<double[]> intervals) {
        intervals.sort(Comparator.comparingDouble(interval -> interval[0]));
        double total = 0.0;
        double currentStart = intervals.get(0)[0];
        double currentEnd = intervals.get(0)[1];

        for (int i = 1; i < intervals.size(); i++) {
            double start = intervals.get(i)[0];
            double end = intervals.get(i)[1];
            if (start <= currentEnd) {
                currentEnd = Math.max(currentEnd, end);
            } else {
                total += currentEnd - currentStart;
                currentStart = start;
                currentEnd = end;
            }
        }

        total += currentEnd - currentStart;
        return total;
    }

    boolean isCrossingNode(Map<String, Object> tags) {
        return hasTag(tags, "highway", "crossing")
                || hasTag(tags, "footway", "crossing")
                || hasTag(tags, "cycleway", "crossing")
                || hasAnyCrossingTag(tags)
                || hasTag(tags, "crossing:signals", "yes")
                || hasTag(tags, "crossing:markings", "yes")
                || hasTag(tags, "railway", "crossing")
                || hasTag(tags, "railway", "level_crossing");
    }

    private boolean hasAnyCrossingTag(Map<String, Object> tags) {
        String crossing = clean(tags.get("crossing"));
        return crossing != null && !crossing.equals("no") && !crossing.equals("none");
    }

    private boolean hasTag(Map<String, Object> tags, String key, String expected) {
        return expected.equals(clean(tags.get(key)));
    }

    private String clean(Object value) {
        if (value == null) {
            return null;
        }
        String cleaned = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        return cleaned.isEmpty() ? null : cleaned;
    }
}
