/**
 * OpenFreeMap base-map styles (free, no API key; vector tiles + MapLibre
 * styles). See https://openfreemap.org/quick_start/.
 *
 * The raster version of this app used SVG gamma filters on the tile images to
 * imitate the QGIS paper figures. A CSS/SVG filter on a continuously redrawn
 * WebGL canvas is expensive and unreliable in Safari, so the same tone curve
 * (gamma, then brightness 1.02 and contrast 1.02) is applied to the style's
 * colours instead, once, when the style is loaded.
 */

export const BASEMAP_STYLES = Object.freeze({
    light: 'https://tiles.openfreemap.org/styles/positron',
    dark: 'https://tiles.openfreemap.org/styles/dark',
});

// QGIS gamma 0.30 → exponent ~3.33 (light), gamma 1.70 → exponent ~0.588 (dark).
export const TONE = Object.freeze({
    light: { exponent: 3.33, brightness: 1.02, contrast: 1.02 },
    dark: { exponent: 0.588, brightness: 1.02, contrast: 1.02 },
});

export const BASEMAP_ATTRIBUTION = [
    '<a href="https://openfreemap.org" target="_blank" rel="noopener noreferrer">OpenFreeMap</a>',
    '<a href="https://www.openmaptiles.org/" target="_blank" rel="noopener noreferrer">&copy; OpenMapTiles</a>',
    'Data from <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener noreferrer">OpenStreetMap</a>',
].join(' ');

/** Background colour of each style after toning — used for the empty map container. */
export const BASEMAP_BACKGROUND = Object.freeze({
    light: '#dcdfd6',
    dark: '#292929',
});

const clamp01 = (v) => Math.min(1, Math.max(0, v));

function hslToRgb(h, s, l) {
    const hue = (((h % 360) + 360) % 360) / 360;
    if (s === 0) return [l, l, l];
    const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
    const p = 2 * l - q;
    const channel = (t) => {
        let tt = t;
        if (tt < 0) tt += 1;
        if (tt > 1) tt -= 1;
        if (tt < 1 / 6) return p + (q - p) * 6 * tt;
        if (tt < 1 / 2) return q;
        if (tt < 2 / 3) return p + (q - p) * (2 / 3 - tt) * 6;
        return p;
    };
    return [channel(hue + 1 / 3), channel(hue), channel(hue - 1 / 3)];
}

/** Parse #rgb, #rrggbb, rgb(a)() and hsl(a)() into [r, g, b] (0–1) + alpha. */
function parseColor(value) {
    const str = value.trim().toLowerCase();
    let m = str.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/);
    if (m) {
        const hex = m[1].length === 3 ? m[1].split('').map((c) => c + c).join('') : m[1];
        return {
            rgb: [0, 2, 4].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255),
            alpha: 1,
        };
    }
    m = str.match(/^rgba?\(([^)]+)\)$/);
    if (m) {
        const parts = m[1].split(',').map((p) => parseFloat(p));
        if (parts.length < 3 || parts.some((p) => Number.isNaN(p))) return null;
        return { rgb: parts.slice(0, 3).map((c) => c / 255), alpha: parts[3] ?? 1 };
    }
    m = str.match(/^hsla?\(([^)]+)\)$/);
    if (m) {
        const parts = m[1].split(',').map((p) => parseFloat(p));
        if (parts.length < 3 || parts.some((p) => Number.isNaN(p))) return null;
        return { rgb: hslToRgb(parts[0], parts[1] / 100, parts[2] / 100), alpha: parts[3] ?? 1 };
    }
    return null;
}

function toneColor(value, { exponent, brightness, contrast }) {
    const parsed = parseColor(value);
    if (!parsed) return value;
    const [r, g, b] = parsed.rgb.map((c) => {
        const gamma = Math.pow(clamp01(c), exponent);
        const bright = gamma * brightness;
        return Math.round(clamp01((bright - 0.5) * contrast + 0.5) * 255);
    });
    return `rgba(${r}, ${g}, ${b}, ${parsed.alpha})`;
}

/** Recursively tone every colour string, including inside expressions. */
function toneValue(value, tone) {
    if (typeof value === 'string') return toneColor(value, tone);
    if (Array.isArray(value)) return value.map((v) => toneValue(v, tone));
    if (value && typeof value === 'object') {
        return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, toneValue(v, tone)]));
    }
    return value;
}

export function toneStyle(style, tone) {
    return {
        ...style,
        layers: (style.layers || []).map((layer) => {
            if (!layer.paint) return layer;
            const paint = Object.fromEntries(
                Object.entries(layer.paint).map(([prop, value]) => (
                    prop.endsWith('-color') ? [prop, toneValue(value, tone)] : [prop, value]
                )),
            );
            return { ...layer, paint };
        }),
    };
}

const styleCache = new Map();

/**
 * Resolve the toned style object for a mode. Falls back to the plain style
 * URL (MapLibre then fetches it itself) if the style JSON can't be loaded.
 */
export function loadBasemapStyle(mode) {
    const key = mode === 'dark' ? 'dark' : 'light';
    if (!styleCache.has(key)) {
        const promise = fetch(BASEMAP_STYLES[key])
            .then((resp) => {
                if (!resp.ok) throw new Error(`Style request failed (${resp.status})`);
                return resp.json();
            })
            .then((style) => toneStyle(style, TONE[key]))
            .catch(() => {
                styleCache.delete(key);
                return BASEMAP_STYLES[key];
            });
        styleCache.set(key, promise);
    }
    return styleCache.get(key);
}
