/** Display formatting helpers. Missing values always render as an en dash. */

export const MISSING = '–';

const isNum = (v) => typeof v === 'number' && Number.isFinite(v);

export function formatCoordLabel(lat, lon) {
    return `${lat.toFixed(5)}, ${lon.toFixed(5)}`;
}

/**
 * Number of km decimals for a set of route lengths (metres): short routes get
 * two decimals, longer ones one. Use the same precision for values and diffs.
 */
export function kmDecimalsFor(...lengths) {
    const max = Math.max(0, ...lengths.filter(isNum));
    return max < 10000 ? 2 : 1;
}

export function formatDistance(meters, decimals = kmDecimalsFor(meters)) {
    if (!isNum(meters)) return MISSING;
    return `${(meters / 1000).toFixed(decimals)} km`;
}

/** Signed distance difference; returns null when it rounds to zero. */
export function formatDistanceDiff(deltaMeters, decimals) {
    if (!isNum(deltaMeters)) return null;
    const rounded = Number((deltaMeters / 1000).toFixed(decimals));
    if (rounded === 0) return null;
    return `${rounded > 0 ? '+' : '−'}${Math.abs(rounded).toFixed(decimals)} km`;
}

function durationText(totalMinutes) {
    const mins = Math.round(totalMinutes);
    if (mins < 60) return `${mins} min`;
    const h = Math.floor(mins / 60);
    const m = mins % 60;
    return `${h} h ${String(m).padStart(2, '0')} min`;
}

/** "12 min", "1 h 05 min". */
export function formatDuration(minutes) {
    if (!isNum(minutes)) return MISSING;
    return durationText(Math.max(0, minutes));
}

/** Signed duration difference; returns null when it rounds to zero. */
export function formatDurationDiff(deltaMinutes) {
    if (!isNum(deltaMinutes)) return null;
    const rounded = Math.round(deltaMinutes);
    if (rounded === 0) return null;
    return `${rounded > 0 ? '+' : '−'}${durationText(Math.abs(rounded))}`;
}

/** Share (0–1) as a percentage; null/undefined → en dash. */
export function formatShare(share, decimals = 0) {
    if (!isNum(share)) return MISSING;
    return `${(share * 100).toFixed(decimals)}%`;
}

export function formatNumber(value, decimals = 2) {
    if (!isNum(value)) return MISSING;
    return value.toFixed(decimals);
}

export function formatInteger(value) {
    if (!isNum(value)) return MISSING;
    return Math.round(value).toLocaleString('en-US');
}

export { isNum };
