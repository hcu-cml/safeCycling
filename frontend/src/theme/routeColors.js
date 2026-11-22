// Five-class Red-Yellow-Blue (ColorBrewer RdYlBu) priority palette — matches
// the paper's figures. Light colours (yellow) are only legible on the map with
// a casing line underneath, see ROUTE_CASING.
export const PRIORITY_PALETTE = Object.freeze([
    '#D73027',
    '#FC8D59',
    '#FEE090',
    '#91BFDB',
    '#4575B4',
]);

export const ROUTE_COLORS = Object.freeze({
    fastest: PRIORITY_PALETTE[0],
    balanced: PRIORITY_PALETTE[2],
    safest: PRIORITY_PALETTE[4],
});

export const PRIORITY_GRADIENT = `linear-gradient(90deg, ${PRIORITY_PALETTE
    .map((color, index) => `${color} ${index * 25}%`)
    .join(', ')})`;

/** Casing drawn underneath every route line (dark on light maps, light on dark). */
export const ROUTE_CASING = Object.freeze({
    light: '#1f2937',
    dark: '#f8fafc',
});

/** Neutral start/end marker colours — deliberately not taken from the route palette. */
export const MARKER_COLORS = Object.freeze({
    ink: '#111827',
    paper: '#ffffff',
});

export const ROUTE_ORDER = Object.freeze(['fastest', 'balanced', 'safest']);

export const ROUTE_META = Object.freeze({
    fastest: { color: ROUTE_COLORS.fastest, label: 'Fastest', desc: 'Most direct', dashed: true },
    balanced: { color: ROUTE_COLORS.balanced, label: 'Balanced', desc: 'Slight detour', dashed: false },
    safest: { color: ROUTE_COLORS.safest, label: 'Safest', desc: 'Lowest modelled risk', dashed: false },
});

function hexToRgb(hex) {
    return [
        parseInt(hex.slice(1, 3), 16),
        parseInt(hex.slice(3, 5), 16),
        parseInt(hex.slice(5, 7), 16),
    ];
}

function rgbToHex(rgb) {
    return `#${rgb.map((channel) => Math.round(channel).toString(16).padStart(2, '0')).join('')}`;
}

function interpolateColor(start, end, amount) {
    const startRgb = hexToRgb(start);
    const endRgb = hexToRgb(end);
    return rgbToHex(startRgb.map((channel, index) => channel + (endRgb[index] - channel) * amount));
}

/** Return the interpolated five-class palette color for a 0-100 preference. */
export function getPriorityColor(value) {
    const clampedValue = Math.min(100, Math.max(0, Number(value) || 0));
    const palettePosition = clampedValue / 25;
    const lowerIndex = Math.min(PRIORITY_PALETTE.length - 2, Math.floor(palettePosition));
    const amount = palettePosition - lowerIndex;

    return interpolateColor(PRIORITY_PALETTE[lowerIndex], PRIORITY_PALETTE[lowerIndex + 1], amount);
}
