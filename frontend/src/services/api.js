import { ApiError, errorFromFetchFailure, errorFromResponse, isAbortError } from './errors';
import { formatCoordLabel } from '../utils/format';

const API_BASE = '/api';

async function request(path, { method = 'GET', body, signal } = {}) {
    let resp;
    try {
        resp = await fetch(`${API_BASE}${path}`, {
            method,
            signal,
            headers: body ? { 'Content-Type': 'application/json' } : undefined,
            body: body ? JSON.stringify(body) : undefined,
        });
    } catch (err) {
        throw errorFromFetchFailure(err);
    }
    if (!resp.ok) throw await errorFromResponse(resp);
    try {
        return await resp.json();
    } catch (err) {
        if (isAbortError(err)) throw err;
        throw new ApiError({ status: resp.status, code: 'internal_error' });
    }
}

/** Routing-area metadata: name, centre, bbox, boundary, polygon. */
export function fetchCountryInfo({ signal } = {}) {
    return request('/country', { signal });
}

/** Single route for the given slider coefficients. */
export function computeRoute(payload, { signal } = {}) {
    return request('/route', { method: 'POST', body: payload, signal });
}

/** Fastest / balanced / safest routes as a FeatureCollection. */
export function computeCompare(payload, { signal } = {}) {
    return request('/compare', { method: 'POST', body: payload, signal });
}

/**
 * Forward geocoding via the backend proxy.
 * `fallback` enables the slower Nominatim fallback and must only be set on an
 * explicit submit (Enter), never while the user is typing.
 */
export async function geocodeAddress(query, { limit = 5, fallback = false, signal } = {}) {
    const params = new URLSearchParams({
        q: query,
        limit: String(limit),
        fallback: fallback ? '1' : '0',
    });
    const data = await request(`/geocode?${params}`, { signal });
    return Array.isArray(data) ? data : [];
}

/**
 * Reverse geocoding via the backend proxy. Never rejects except on abort:
 * any failure falls back to a coordinate label.
 */
export async function reverseGeocode(lat, lon, { signal } = {}) {
    const params = new URLSearchParams({ lat: String(lat), lon: String(lon) });
    try {
        const data = await request(`/reverse?${params}`, { signal });
        const label = typeof data?.label === 'string' ? data.label.trim() : '';
        return label || formatCoordLabel(lat, lon);
    } catch (err) {
        if (isAbortError(err)) throw err;
        return formatCoordLabel(lat, lon);
    }
}
