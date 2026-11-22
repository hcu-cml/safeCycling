import { useState, useCallback, useRef, useEffect } from 'react';
import { geocodeAddress } from '../services/api';
import { isAbortError, toUserMessage } from '../services/errors';
import { pointInBoundary } from '../utils/geometry';

// "50.7264, 7.1262" or "50.7264 7.1262"
const COORD_REGEX = /^\s*(-?\d{1,2}(?:\.\d+)?)\s*[,\s]\s*(-?\d{1,3}(?:\.\d+)?)\s*$/;
const MIN_QUERY = 2;
const IDLE = { status: 'idle', results: [], error: null, fallback: false };

function parseCoordinates(text) {
    const match = text.match(COORD_REGEX);
    if (!match) return null;
    const lat = parseFloat(match[1]);
    const lon = parseFloat(match[2]);
    if (lat < -90 || lat > 90 || lon < -180 || lon > 180) return null;
    return { lat, lon };
}

const optionId = (label, lat, lon) => `${label.toLowerCase()}|${lat.toFixed(5)}|${lon.toFixed(5)}`;

/** Validate, restrict to the routing area and dedupe (label + ~1 m coords). */
function normaliseResults(data, boundary) {
    const seen = new Set();
    const out = [];
    for (const item of data) {
        const lat = Number(item?.lat);
        const lon = Number(item?.lon);
        const label = typeof item?.label === 'string' ? item.label.trim() : '';
        if (!label || !Number.isFinite(lat) || !Number.isFinite(lon)) continue;
        if (boundary && !pointInBoundary(lat, lon, boundary)) continue;
        const id = optionId(label, lat, lon);
        if (seen.has(id)) continue;
        seen.add(id);
        out.push({ id, label, lat, lon });
    }
    return out;
}

/**
 * Debounced, cancellable geocoding.
 * Typing searches Photon only; `submit()` (Enter) also allows the slower
 * Nominatim fallback. Only the latest request may update state.
 */
export default function useGeocoding(boundary, delay = 300) {
    const [query, setQueryState] = useState('');
    const [state, setState] = useState(IDLE);
    const requestId = useRef(0);
    const controller = useRef(null);
    const timer = useRef(null);
    const boundaryRef = useRef(boundary);

    useEffect(() => {
        boundaryRef.current = boundary;
    }, [boundary]);

    const cancel = useCallback(() => {
        requestId.current += 1;
        if (timer.current) {
            clearTimeout(timer.current);
            timer.current = null;
        }
        if (controller.current) {
            controller.current.abort();
            controller.current = null;
        }
    }, []);

    const search = useCallback(async (text, { fallback }) => {
        cancel();
        const id = requestId.current;
        const trimmed = text.trim();

        if (trimmed.length < MIN_QUERY) {
            setState(IDLE);
            return;
        }

        const coords = parseCoordinates(trimmed);
        if (coords) {
            const inside = pointInBoundary(coords.lat, coords.lon, boundaryRef.current);
            const label = `${coords.lat.toFixed(5)}, ${coords.lon.toFixed(5)}`;
            setState({
                status: 'done',
                results: inside ? [{ id: optionId(label, coords.lat, coords.lon), label, ...coords }] : [],
                error: null,
                fallback: true,
            });
            return;
        }

        const ctrl = new AbortController();
        controller.current = ctrl;
        setState((prev) => ({ ...prev, status: 'loading', error: null }));
        try {
            const data = await geocodeAddress(trimmed, { limit: 5, fallback, signal: ctrl.signal });
            if (id !== requestId.current) return;
            setState({ status: 'done', results: normaliseResults(data, boundaryRef.current), error: null, fallback });
        } catch (err) {
            if (isAbortError(err) || id !== requestId.current) return;
            setState({ status: 'error', results: [], error: toUserMessage(err), fallback });
        } finally {
            if (controller.current === ctrl) controller.current = null;
        }
    }, [cancel]);

    const setQuery = useCallback((text) => {
        setQueryState(text);
        cancel();
        if (text.trim().length < MIN_QUERY) {
            setState(IDLE);
            return;
        }
        if (parseCoordinates(text.trim())) {
            search(text, { fallback: false });
            return;
        }
        // Show the spinner during the debounce; keep old results meanwhile.
        setState((prev) => ({ ...prev, status: 'loading', error: null }));
        timer.current = setTimeout(() => {
            timer.current = null;
            search(text, { fallback: false });
        }, delay);
    }, [cancel, search, delay]);

    /** Explicit submit (Enter): search now, Nominatim fallback allowed. */
    const submit = useCallback(() => search(query, { fallback: true }), [search, query]);

    const clear = useCallback(() => {
        cancel();
        setQueryState('');
        setState(IDLE);
    }, [cancel]);

    useEffect(() => cancel, [cancel]);

    return { query, setQuery, submit, clear, minQueryLength: MIN_QUERY, ...state };
}
