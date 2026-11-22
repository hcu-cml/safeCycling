import { useState, useEffect, useCallback } from 'react';
import { fetchCountryInfo } from '../services/api';
import { isAbortError, toUserMessage } from '../services/errors';

/** Routing-area metadata (boundary, bbox …) with a retry handle. */
export default function useCountryInfo() {
    const [attempt, setAttempt] = useState(0);
    const [state, setState] = useState({ status: 'loading', data: null, error: null });

    useEffect(() => {
        const ctrl = new AbortController();
        setState((prev) => ({ ...prev, status: 'loading', error: null }));
        fetchCountryInfo({ signal: ctrl.signal })
            .then((data) => setState({ status: 'ready', data, error: null }))
            .catch((err) => {
                if (isAbortError(err)) return;
                setState({
                    status: 'error',
                    data: null,
                    error: `Couldn't load the routing area. ${toUserMessage(err)}`,
                });
            });
        return () => ctrl.abort();
    }, [attempt]);

    const retry = useCallback(() => setAttempt((n) => n + 1), []);

    return { ...state, retry };
}
