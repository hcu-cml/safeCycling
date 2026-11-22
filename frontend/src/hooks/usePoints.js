import { useReducer, useCallback, useRef, useEffect } from 'react';
import { reverseGeocode } from '../services/api';
import { formatCoordLabel } from '../utils/format';
import { squaredDistance } from '../utils/geometry';

let nextId = 1;

function makePosition({ lat, lon, label }, labelPending = false) {
    return {
        id: nextId++,
        lat,
        lon,
        label: label || formatCoordLabel(lat, lon),
        labelPending,
    };
}

const INITIAL = { start: null, end: null };

function reducer(state, action) {
    switch (action.type) {
        case 'click': {
            // Start first, then destination; afterwards move the nearer marker.
            const { pos } = action;
            if (!state.start) return { ...state, start: pos };
            if (!state.end) return { ...state, end: pos };
            const nearerIsStart = squaredDistance(pos, state.start) <= squaredDistance(pos, state.end);
            return nearerIsStart ? { ...state, start: pos } : { ...state, end: pos };
        }
        case 'set':
            return { ...state, [action.which]: action.pos };
        case 'label': {
            // Drop labels for positions that have since been replaced.
            const { id, label } = action;
            const patch = (pos) => (pos?.id === id ? { ...pos, label, labelPending: false } : pos);
            const start = patch(state.start);
            const end = patch(state.end);
            return start === state.start && end === state.end ? state : { start, end };
        }
        case 'swap':
            return { start: state.end, end: state.start };
        case 'reset':
            return INITIAL;
        default:
            return state;
    }
}

/**
 * Start/destination state. Map clicks and marker drags place the point
 * immediately with a coordinate label, then fill in an address from
 * /api/reverse; late answers for moved points are discarded by id.
 */
export default function usePoints() {
    const [points, dispatch] = useReducer(reducer, INITIAL);
    const lookups = useRef(new Set());

    const lookupLabel = useCallback((pos) => {
        const ctrl = new AbortController();
        lookups.current.add(ctrl);
        reverseGeocode(pos.lat, pos.lon, { signal: ctrl.signal })
            .then((label) => dispatch({ type: 'label', id: pos.id, label }))
            .catch(() => {})
            .finally(() => lookups.current.delete(ctrl));
    }, []);

    const abortLookups = useCallback(() => {
        lookups.current.forEach((ctrl) => ctrl.abort());
        lookups.current.clear();
    }, []);

    /** Map click: start, then destination, then move the nearer one. */
    const placeByClick = useCallback(({ lat, lon }) => {
        const pos = makePosition({ lat, lon }, true);
        dispatch({ type: 'click', pos });
        lookupLabel(pos);
    }, [lookupLabel]);

    /** Marker drag: move a specific point and look up its new address. */
    const movePoint = useCallback((which, { lat, lon }) => {
        const pos = makePosition({ lat, lon }, true);
        dispatch({ type: 'set', which, pos });
        lookupLabel(pos);
    }, [lookupLabel]);

    /** Search pick (already labelled) or clear with null. */
    const setPoint = useCallback((which, place) => {
        dispatch({ type: 'set', which, pos: place ? makePosition(place) : null });
    }, []);

    const swap = useCallback(() => dispatch({ type: 'swap' }), []);

    const reset = useCallback(() => {
        abortLookups();
        dispatch({ type: 'reset' });
    }, [abortLookups]);

    useEffect(() => abortLookups, [abortLookups]);

    return { points, placeByClick, movePoint, setPoint, swap, reset };
}
