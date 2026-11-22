/**
 * Ray-casting point-in-polygon test.
 * Polygon is an array of [lon, lat] pairs (GeoJSON order from the backend).
 * Point is given as (lat, lon).
 */
export function pointInPolygon(lat, lon, polygon) {
    if (!polygon || polygon.length < 3) return true; // no polygon → allow

    let inside = false;
    for (let i = 0, j = polygon.length - 1; i < polygon.length; j = i++) {
        const xi = polygon[i][1]; // lat
        const yi = polygon[i][0]; // lon
        const xj = polygon[j][1]; // lat
        const yj = polygon[j][0]; // lon

        const intersect =
            (yi > lon) !== (yj > lon) &&
            lat < ((xj - xi) * (lon - yi)) / (yj - yi) + xi;

        if (intersect) inside = !inside;
    }
    return inside;
}

export function pointInBoundary(lat, lon, boundary, fallbackPolygon = null) {
    if (!boundary) return pointInPolygon(lat, lon, fallbackPolygon);
    if (Array.isArray(boundary)) return pointInPolygon(lat, lon, boundary);

    const geometries = boundaryGeometries(boundary);
    if (geometries.length === 0) return pointInPolygon(lat, lon, fallbackPolygon);

    return geometries.some((geometry) => pointInGeometry(lat, lon, geometry));
}

/**
 * Cheap squared distance (equirectangular approximation) — only for
 * comparing which of two nearby points is closer.
 */
export function squaredDistance(a, b) {
    const meanLat = ((a.lat + b.lat) / 2) * (Math.PI / 180);
    const dx = (a.lon - b.lon) * Math.cos(meanLat);
    const dy = a.lat - b.lat;
    return dx * dx + dy * dy;
}

/** All polygon geometries of a GeoJSON Feature/FeatureCollection/geometry. */
export function boundaryGeometries(boundary) {
    if (!boundary || Array.isArray(boundary)) return [];
    if (boundary.type === 'FeatureCollection') {
        return (boundary.features || []).map((feature) => feature.geometry).filter(Boolean);
    }
    if (boundary.type === 'Feature') return [boundary.geometry].filter(Boolean);
    return [boundary];
}

function pointInGeometry(lat, lon, geometry) {
    if (!geometry) return false;
    if (geometry.type === 'Polygon') return pointInPolygonRings(lat, lon, geometry.coordinates);
    if (geometry.type === 'MultiPolygon') {
        return (geometry.coordinates || []).some((rings) => pointInPolygonRings(lat, lon, rings));
    }
    return false;
}

function pointInPolygonRings(lat, lon, rings) {
    if (!rings || rings.length === 0) return false;
    const [outer, ...holes] = rings;
    if (!pointInPolygon(lat, lon, outer)) return false;
    return !holes.some((hole) => pointInPolygon(lat, lon, hole));
}
