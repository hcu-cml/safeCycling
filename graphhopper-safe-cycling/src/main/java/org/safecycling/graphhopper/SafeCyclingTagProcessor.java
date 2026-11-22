package org.safecycling.graphhopper;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class SafeCyclingTagProcessor {
    private static final double MAX_WIDTH_THRESHOLD = 25.0;
    private static final double MAX_LANES_THRESHOLD = 8.0;
    private static final double WIDTH_THRESHOLD_FOR_TWO_LANES = 5.5;
    private static final double DEFAULT_MAXSPEED_RESIDENTIAL = 50.0;
    private static final double DEFAULT_MAXSPEED_SECONDARY = 50.0;
    private static final double MAXSPEED_FOR_LIVING_STREET = 7.0;
    private static final double NONE_SPEED_REPLACEMENT = 130.0;
    private static final double MAX_REASONABLE_MAXSPEED = NONE_SPEED_REPLACEMENT;
    private static final Pattern LIST_SPLIT = Pattern.compile("[;,]");
    private static final double MPH_TO_KMH = 1.60934;
    private static final Pattern MAXSPEED_KMH = Pattern.compile("^(\\d+(?:\\.\\d+)?)\\s*(?:km/h|kmh|kph)?$");
    private static final Pattern MAXSPEED_MPH = Pattern.compile("^(\\d+(?:\\.\\d+)?)\\s*mph$");
    private static final Pattern MAXSPEED_ZONE = Pattern.compile("^(?:[a-z]{2}:)?zone:?(\\d+(?:\\.\\d+)?)$");
    /** German implicit maxspeed values (OSM wiki "Implicit maxspeed values"); others are treated as missing. */
    private static final Map<String, Double> IMPLICIT_MAXSPEEDS = Map.of(
            "de:urban", 50.0,
            "de:rural", 100.0,
            "de:living_street", MAXSPEED_FOR_LIVING_STREET,
            "walk", MAXSPEED_FOR_LIVING_STREET,
            "de:bicycle_road", 30.0,
            "de:motorway", NONE_SPEED_REPLACEMENT,
            "none", NONE_SPEED_REPLACEMENT
    );

    private static final Set<String> HIGHWAYS_FOR_LANE_DEFAULTS = Set.of(
            "motorway", "trunk", "primary", "secondary",
            "tertiary", "unclassified", "residential", "living_street"
    );
    private static final List<String> PARKING_COLUMNS = List.of(
            "parking:lane:both:parallel", "parking:lane:left:parallel",
            "parking:lane:right:parallel", "parking:lane:both",
            "parking:lane:left", "parking:lane:right",
            "parking:both", "parking:left", "parking:right"
    );
    private static final Set<String> PARKING_STYLES = Set.of(
            "marked", "separate", "parallel", "on_street", "diagonal",
            "half_on_kerb", "on_kerb", "street_side", "perpendicular",
            "painted_area_only", "lane", "shoulder", "yes"
    );
    private final double laneNormalizationMax;

    public SafeCyclingTagProcessor() {
        this(MAX_LANES_THRESHOLD);
    }

    public SafeCyclingTagProcessor(double laneNormalizationMax) {
        if (laneNormalizationMax <= 0.0) {
            throw new IllegalArgumentException("laneNormalizationMax must be > 0");
        }
        this.laneNormalizationMax = laneNormalizationMax;
    }

    public SafeCyclingEdgeAttributes process(Map<String, String> rawTags, boolean isCrossing) {
        return process(rawTags, isCrossing, TravelDirection.FORWARD);
    }

    public SafeCyclingEdgeAttributes process(
            Map<String, String> rawTags,
            boolean isCrossing,
            TravelDirection direction
    ) {
        Map<String, String> directionalTags = direction == TravelDirection.REVERSE
                ? reverseDirectionalTags(rawTags)
                : rawTags;
        return processDirectionalTags(directionalTags, isCrossing, direction);
    }

    private SafeCyclingEdgeAttributes processDirectionalTags(
            Map<String, String> rawTags,
            boolean isCrossing,
            TravelDirection direction
    ) {
        String highway = firstToken(rawTags.get("highway"));
        String bicycle = normalizeBicycle(rawTags.get("bicycle"));
        double width = normalizeWidth(rawTags.get("width"));
        double maxspeed = normalizeMax(rawTags.get("maxspeed"), true);
        double lanes = normalizeMax(rawTags.get("lanes"), false);

        if ("residential".equals(highway) && maxspeed == 0.0) {
            maxspeed = DEFAULT_MAXSPEED_RESIDENTIAL;
        }
        if ("secondary".equals(highway) && maxspeed == 0.0) {
            maxspeed = DEFAULT_MAXSPEED_SECONDARY;
        }
        if (width > MAX_WIDTH_THRESHOLD) {
            width = width / 100.0;
        }
        if (lanes > MAX_LANES_THRESHOLD) {
            lanes = 1.0;
        }
        if (lanes == 0.0 && highway != null && HIGHWAYS_FOR_LANE_DEFAULTS.contains(highway)) {
            lanes = width >= WIDTH_THRESHOLD_FOR_TWO_LANES ? 2.0 : 1.0;
        }
        if ("living_street".equals(highway)) {
            maxspeed = MAXSPEED_FOR_LIVING_STREET;
        }
        maxspeed = clampMaxspeed(maxspeed);

        boolean hasParking = hasStreetParking(rawTags);
        boolean independentLane = isIndependentLane(rawTags, highway, bicycle);
        boolean separatedLane = isSeparatedLane(rawTags, bicycle, direction);
        boolean cycleLane = isCycleLane(rawTags, direction);
        boolean safetyLane = isSafetyLane(rawTags, direction);
        boolean pushLane = isPushLane(highway, bicycle);
        boolean bannedLane = isBannedLane(rawTags, highway, bicycle);
        boolean sharedLane = !independentLane
                && !separatedLane
                && !cycleLane
                && !safetyLane
                && !bannedLane
                && !pushLane;

        return new SafeCyclingEdgeAttributes(
                highway,
                bicycle,
                maxspeed,
                lanes,
                width,
                maxspeed / 100.0,
                lanes / laneNormalizationMax,
                hasParking,
                isCrossing,
                independentLane,
                separatedLane,
                cycleLane,
                safetyLane,
                pushLane,
                bannedLane,
                sharedLane
        );
    }

    private Map<String, String> reverseDirectionalTags(Map<String, String> rawTags) {
        java.util.LinkedHashMap<String, String> reversedTags = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> entry : rawTags.entrySet()) {
            reversedTags.put(swapLeftRight(entry.getKey()), entry.getValue());
        }
        return reversedTags;
    }

    private String swapLeftRight(String key) {
        String placeholder = "\u0000";
        return key
                .replace(":left", placeholder)
                .replace(":right", ":left")
                .replace(placeholder, ":right");
    }

    private boolean isIndependentLane(Map<String, String> tags, String highway, String bicycle) {
        return "cycleway".equals(highway)
                || ("path".equals(highway) && "designated".equals(bicycle))
                || (isOneOf(highway, "residential", "service")
                && "designated".equals(bicycle) && isTag(tags, "foot", "designated"))
                || ("track".equals(highway)
                && "designated".equals(bicycle) && isTag(tags, "foot", "designated"))
                || ("footway".equals(highway) && isOneOf(bicycle, "yes", "designated"))
                || (isOneOf(highway, "track", "service", "path")
                && "yes".equals(bicycle) && isTag(tags, "foot", "yes"))
                || isTag(tags, "bicycle_road", "yes")
                || ("path".equals(highway) && "yes".equals(bicycle));
    }

    private boolean isSeparatedLane(Map<String, String> tags, String bicycle, TravelDirection direction) {
        return isTag(tags, "cycleway:right", "track")
                || "use_sidepath".equals(bicycle)
                || ("yes".equals(bicycle)
                && isTag(tags, "cycleway:right", "separate")
                && isTag(tags, "sidewalk:right", "separate"))
                || isTag(tags, "sidewalk:right:bicycle", "yes")
                || isTagIn(tags, "cycleway", "track", "separate")
                || isTagIn(tags, "cycleway:both", "track", "separate")
                || isTag(tags, "cycleway:right", "separate")
                || (direction == TravelDirection.REVERSE
                && (isTagIn(tags, "cycleway", "opposite_track")
                || isTagIn(tags, "cycleway:right", "opposite_track")));
    }

    private boolean isCycleLane(Map<String, String> tags, TravelDirection direction) {
        return isTag(tags, "cycleway:right", "lane")
                || isTag(tags, "cycleway:right:lane", "exclusive")
                || isTag(tags, "cycleway:both", "lane")
                || isTag(tags, "cycleway:both:lane", "exclusive")
                || (isTag(tags, "cycleway:right", "lane")
                && !isTag(tags, "cycleway:right:lane", "advisory"))
                || isTag(tags, "cycleway:right:bicycle", "exclusive")
                || isTag(tags, "cycleway", "lane")
                || (direction == TravelDirection.REVERSE
                && (isTagIn(tags, "cycleway", "opposite_lane")
                || isTagIn(tags, "cycleway:right", "opposite_lane")));
    }

    private boolean isSafetyLane(Map<String, String> tags, TravelDirection direction) {
        return (isTag(tags, "cycleway:right", "lane")
                && isTag(tags, "cycleway:right:lane", "advisory"))
                || (isTag(tags, "cycleway:both", "lane")
                && isTag(tags, "cycleway:both:lane", "advisory"))
                || isTag(tags, "cycleway:right", "share_busway")
                || (direction == TravelDirection.REVERSE
                && isTagIn(tags, "cycleway", "opposite_share_busway"));
    }

    private boolean isPushLane(String highway, String bicycle) {
        return ("footway".equals(highway) && bicycle == null)
                || ("path".equals(highway) && bicycle == null)
                || ("footway".equals(highway) && "no".equals(bicycle))
                || ("path".equals(highway) && "no".equals(bicycle))
                || "steps".equals(highway)
                // bicycle=dismount means cyclists must push, whatever the highway type.
                || "dismount".equals(bicycle)
                // German pedestrian zones are push-only unless signed "Radfahrer frei" (bicycle=yes etc.).
                || ("pedestrian".equals(highway) && (bicycle == null || "no".equals(bicycle)));
    }

    private boolean isBannedLane(Map<String, String> tags, String highway, String bicycle) {
        boolean alreadyBanned = isTag(tags, "banned_lane", "1") || isTag(tags, "banned_lane", "true");
        return ("no".equals(bicycle) && !alreadyBanned)
                || isOneOf(highway, "motorway", "motorway_link")
                || isTag(tags, "motorroad", "yes")
                || "corridor".equals(highway);
    }

    private boolean hasStreetParking(Map<String, String> tags) {
        for (String column : PARKING_COLUMNS) {
            String value = normalizeTagValue(tags.get(column));
            if (value != null && PARKING_STYLES.contains(value)) {
                return true;
            }
        }
        return false;
    }

    private boolean isTag(Map<String, String> tags, String key, String expected) {
        return expected.equals(normalizeTagValue(tags.get(key)));
    }

    private boolean isTagIn(Map<String, String> tags, String key, String... expectedValues) {
        return isOneOf(normalizeTagValue(tags.get(key)), expectedValues);
    }

    private boolean isOneOf(String value, String... expectedValues) {
        if (value == null) {
            return false;
        }
        for (String expected : expectedValues) {
            if (expected.equals(value)) {
                return true;
            }
        }
        return false;
    }

    private String normalizeBicycle(String value) {
        String cleaned = toCleanString(value);
        if (cleaned == null) {
            return null;
        }
        for (String token : LIST_SPLIT.split(cleaned)) {
            String normalized = stripQuotes(token.trim());
            if (normalized.isBlank() || isMissingValue(normalized)) {
                continue;
            }
            if ("dismount".equals(normalized)) {
                return "dismount";
            }
            if ("no".equals(normalized)) {
                return "no";
            }
            return normalized;
        }
        return null;
    }

    private String firstToken(String value) {
        String cleaned = toCleanString(value);
        if (cleaned == null) {
            return null;
        }
        for (String token : LIST_SPLIT.split(cleaned)) {
            String normalized = stripQuotes(token.trim());
            if (!normalized.isBlank()) {
                return normalized;
            }
        }
        return null;
    }

    private String normalizeTagValue(String value) {
        return firstToken(value);
    }

    private String toCleanString(String value) {
        if (value == null) {
            return null;
        }
        String cleaned = value.trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        cleaned = cleaned.replace("[", "").replace("]", "").toLowerCase(Locale.ROOT);
        if (isMissingValue(cleaned)) {
            return null;
        }
        return cleaned;
    }

    private boolean isMissingValue(String value) {
        return Set.of("nan", "none", "null", "na").contains(value);
    }

    private String stripQuotes(String value) {
        return value.replace("'", "").replace("\"", "");
    }

    private double normalizeMax(String value, boolean isMaxspeed) {
        String cleaned = toCleanNumericString(value);
        if (cleaned == null) {
            return 0.0;
        }

        double max = 0.0;
        String[] tokens = isMaxspeed ? LIST_SPLIT.split(cleaned) : cleaned.split(",");
        for (String token : tokens) {
            double parsed = isMaxspeed ? parseMaxspeed(token.trim()) : parseDoubleOrZero(token.trim());
            if (parsed > max) {
                max = parsed;
            }
        }
        return max;
    }

    private String toCleanNumericString(String value) {
        if (value == null) {
            return null;
        }
        String cleaned = value.trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        cleaned = cleaned.replace("[", "").replace("]", "").toLowerCase(Locale.ROOT);
        if (Set.of("nan", "null", "na").contains(cleaned)) {
            return null;
        }
        return cleaned;
    }

    /**
     * Parses one maxspeed token in km/h. Returns 0.0 (the same as a missing tag, so highway defaults apply)
     * for values that carry no usable speed, e.g. "signals" or "variable".
     */
    private double parseMaxspeed(String value) {
        String token = stripQuotes(value).trim();
        if (token.isEmpty()) {
            return 0.0;
        }
        Double implicit = IMPLICIT_MAXSPEEDS.get(token);
        if (implicit != null) {
            return implicit;
        }
        java.util.regex.Matcher matcher = MAXSPEED_KMH.matcher(token);
        if (matcher.matches()) {
            return Double.parseDouble(matcher.group(1));
        }
        matcher = MAXSPEED_MPH.matcher(token);
        if (matcher.matches()) {
            return Double.parseDouble(matcher.group(1)) * MPH_TO_KMH;
        }
        matcher = MAXSPEED_ZONE.matcher(token);
        if (matcher.matches()) {
            return Double.parseDouble(matcher.group(1));
        }
        return parseDoubleOrZero(token);
    }

    private double clampMaxspeed(double maxspeed) {
        if (!Double.isFinite(maxspeed) || maxspeed < 0.0) {
            return 0.0;
        }
        return Math.min(maxspeed, MAX_REASONABLE_MAXSPEED);
    }

    private double normalizeWidth(String value) {
        String cleaned = toCleanString(value);
        if (cleaned == null) {
            return 0.0;
        }

        double maxWidth = 0.0;
        for (String token : cleaned.split(",")) {
            String[] parts = token.trim().split("\\s+");
            if (parts.length == 0 || parts[0].isBlank()) {
                continue;
            }
            double parsed = parseDoubleOrZero(parts[0]);
            String unit = parts.length > 1 ? parts[1] : "m";
            double multiplier = switch (unit) {
                case "cm" -> 0.01;
                case "ft" -> 0.3048;
                default -> 1.0;
            };
            maxWidth = Math.max(maxWidth, parsed * multiplier);
        }
        return maxWidth;
    }

    private double parseDoubleOrDefault(String value, double defaultValue) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private double parseDoubleOrZero(String value) {
        return parseDoubleOrDefault(value, 0.0);
    }
}
