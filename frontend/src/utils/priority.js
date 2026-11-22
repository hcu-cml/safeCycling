/**
 * Route-priority slider helpers.
 *
 * Slider value (0–100) ↔ cost coefficients (x, y):
 *   0   → x=1, y=0   (fastest: pure length)
 *   50  → x=1, y=1   (balanced: length * (1 + score))
 *   100 → x=0, y=1   (safest: pure safety score)
 * Linear interpolation between stops, so the pair is always valid:
 * x == 1 with y in [0, 1], or y == 1 with x in [0, 1].
 */
export function sliderToCoeffs(value) {
    if (value <= 50) {
        return { x: 1.0, y: value / 50 };
    }
    return { x: 1.0 - (value - 50) / 50, y: 1.0 };
}

const clamp01 = (v) => Math.min(1, Math.max(0, v));

/**
 * Inverse of sliderToCoeffs: the slider position a returned route was
 * computed for. Returns null if the coefficients are missing.
 */
export function coeffsToSlider(x, y) {
    const hasX = typeof x === 'number' && Number.isFinite(x);
    const hasY = typeof y === 'number' && Number.isFinite(y);
    if (!hasX || !hasY) return null;
    if (x >= y) {
        // x == 1 branch (fastest → balanced). Normalise in case x != 1.
        return 50 * clamp01(x > 0 ? y / x : 0);
    }
    // y == 1 branch (balanced → safest).
    return 50 + 50 * (1 - clamp01(y > 0 ? x / y : 0));
}

/** Short human-readable name for a slider position. */
export function priorityLabel(value) {
    if (value == null) return 'Custom';
    if (value <= 5) return 'Fastest';
    if (value < 45) return 'Mostly fast';
    if (value <= 55) return 'Balanced';
    if (value < 95) return 'Mostly safe';
    return 'Safest';
}

export function priorityDescription(value) {
    if (value <= 5) return 'Shortest route, ignoring the safety score.';
    if (value < 45) return 'Mostly short, with some preference for safer streets.';
    if (value <= 55) return 'Weighs distance and safety together.';
    if (value < 95) return 'Prefers safer streets, accepting longer detours.';
    return 'Minimises the modelled risk, regardless of detours.';
}
