import { useState, useCallback, useRef, useEffect } from 'react';
import { computeRoute, computeCompare } from '../services/api';
import { isAbortError, toUserMessage } from '../services/errors';

const IDLE = { route: null, compareRoutes: null, loading: false, error: null };

/**
 * Routing state with debounced, cancellable requests.
 *
 * Every request gets an id; responses from anything but the latest request
 * are dropped, and starting a new request (or cancel/clear) aborts the
 * in-flight fetch. Previous results stay visible while a new request runs,
 * unless `clear()` is called.
 */
export default function useRouting({ debounceMs = 350 } = {}) {
    const [state, setState] = useState(IDLE);
    const requestId = useRef(0);
    const controller = useRef(null);
    const timer = useRef(null);
    const lastParams = useRef(null);

    const abortPending = useCallback(() => {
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

    const run = useCallback(async (params, id) => {
        const ctrl = new AbortController();
        controller.current = ctrl;
        const { start, end, compare, x, y } = params;
        const payload = {
            start_lat: start.lat,
            start_lon: start.lon,
            end_lat: end.lat,
            end_lon: end.lon,
        };

        try {
            const result = compare
                ? await computeCompare(payload, { signal: ctrl.signal })
                : await computeRoute({ ...payload, x, y }, { signal: ctrl.signal });
            if (id !== requestId.current) return;
            setState({
                route: compare ? null : result,
                compareRoutes: compare ? result : null,
                loading: false,
                error: null,
            });
        } catch (err) {
            if (isAbortError(err) || id !== requestId.current) return;
            setState((prev) => ({
                ...prev,
                route: compare ? prev.route : null,
                compareRoutes: compare ? null : prev.compareRoutes,
                loading: false,
                error: toUserMessage(err),
            }));
        } finally {
            if (controller.current === ctrl) controller.current = null;
        }
    }, []);

    /** Schedule a request (debounced). Cancels anything pending or in flight. */
    const request = useCallback((params, { delay = debounceMs } = {}) => {
        abortPending();
        lastParams.current = params;
        const id = requestId.current;
        setState((prev) => (prev.loading && !prev.error ? prev : { ...prev, loading: true, error: null }));
        timer.current = setTimeout(() => {
            timer.current = null;
            run(params, id);
        }, delay);
    }, [abortPending, run, debounceMs]);

    /** Re-run the last request immediately (e.g. after an error). */
    const retry = useCallback(() => {
        if (lastParams.current) request(lastParams.current, { delay: 0 });
    }, [request]);

    /** Abort pending work but keep the current results. */
    const cancel = useCallback(() => {
        abortPending();
        setState((prev) => (prev.loading ? { ...prev, loading: false } : prev));
    }, [abortPending]);

    /** Abort pending work and drop all results and errors. */
    const clear = useCallback(() => {
        abortPending();
        lastParams.current = null;
        setState((prev) => (
            prev.route || prev.compareRoutes || prev.loading || prev.error ? IDLE : prev
        ));
    }, [abortPending]);

    useEffect(() => abortPending, [abortPending]);

    return { ...state, request, retry, cancel, clear };
}
