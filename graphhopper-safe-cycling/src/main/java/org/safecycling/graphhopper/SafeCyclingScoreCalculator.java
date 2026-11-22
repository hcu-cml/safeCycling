package org.safecycling.graphhopper;

import java.util.Map;

public final class SafeCyclingScoreCalculator {
    private final SafeCyclingScoreConfig config;

    public SafeCyclingScoreCalculator(SafeCyclingScoreConfig config) {
        this.config = config;
    }

    public Double scoreEdge(Map<String, Double> features, Map<String, Boolean> laneFlags) {
        String laneType = activeLaneType(laneFlags);
        Double score = config.defaultScore();

        if (laneType != null) {
            SafeCyclingCoefficientModel model = config.laneModels().get(laneType);
            if (model == null) {
                throw new IllegalArgumentException("No coefficient model configured for " + laneType);
            }
            score = predict(model, features);
        }

        for (Map.Entry<String, Double> override : config.overrides().entrySet()) {
            if (Boolean.TRUE.equals(laneFlags.get(override.getKey()))) {
                score = override.getValue();
            }
        }

        if (score == null) {
            return null;
        }
        if (Double.isNaN(score)) {
            return config.clampMax();
        }
        return Math.min(config.clampMax(), Math.max(config.clampMin(), score));
    }

    private String activeLaneType(Map<String, Boolean> laneFlags) {
        String activeLaneType = null;
        for (String laneType : config.laneTypeOrder()) {
            if (Boolean.TRUE.equals(laneFlags.get(laneType))) {
                activeLaneType = laneType;
            }
        }
        return activeLaneType;
    }

    private double predict(SafeCyclingCoefficientModel model, Map<String, Double> features) {
        double score = model.intercept();
        for (Map.Entry<String, Double> term : model.terms().entrySet()) {
            double termValue = evaluateTerm(term.getKey(), features);
            termValue = scaleTerm(model, term.getKey(), termValue);
            score += term.getValue() * termValue;
        }
        return score;
    }

    private double scaleTerm(SafeCyclingCoefficientModel model, String termName, double value) {
        Map<String, SafeCyclingTermScaling> termScaling = model.termScaling();
        if (termScaling == null || termScaling.isEmpty()) {
            termScaling = config.termScaling();
        }
        if (termScaling == null) {
            return value;
        }

        SafeCyclingTermScaling scaling = termScaling.get(termName);
        if (scaling == null) {
            int prefixIndex = termName.lastIndexOf("__");
            String normalizedName = prefixIndex >= 0 ? termName.substring(prefixIndex + 2) : termName;
            scaling = termScaling.get(normalizedName);
        }
        if (scaling == null) {
            return value;
        }
        if (scaling.scale() == 0.0) {
            throw new IllegalArgumentException("Term scaling for " + termName + " has scale=0");
        }
        return (value - scaling.mean()) / scaling.scale();
    }

    private double evaluateTerm(String termName, Map<String, Double> features) {
        String normalized = termName;
        int prefixIndex = normalized.lastIndexOf("__");
        if (prefixIndex >= 0) {
            normalized = normalized.substring(prefixIndex + 2);
        }
        normalized = normalized.trim();
        if (normalized.isEmpty() || normalized.equals("1")
                || normalized.equals("bias") || normalized.equals("intercept")) {
            return 1.0;
        }

        double value = 1.0;
        for (String part : normalized.split("[\\s:*]+")) {
            if (part.isBlank()) {
                continue;
            }
            if (part.contains("^")) {
                String[] exponentParts = part.split("\\^", 2);
                value *= Math.pow(
                        features.getOrDefault(exponentParts[0], 0.0),
                        Integer.parseInt(exponentParts[1])
                );
            } else {
                value *= features.getOrDefault(part, 0.0);
            }
        }
        return value;
    }
}
