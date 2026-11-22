import { useState, useCallback, useRef, useEffect } from 'react';

/** Callback ref + live height (px) of an element, via ResizeObserver. */
export default function useElementHeight() {
    const [height, setHeight] = useState(0);
    const observer = useRef(null);

    const ref = useCallback((node) => {
        observer.current?.disconnect();
        observer.current = null;
        if (!node) {
            setHeight(0);
            return;
        }
        const update = () => setHeight(Math.round(node.getBoundingClientRect().height));
        update();
        if (typeof ResizeObserver !== 'undefined') {
            observer.current = new ResizeObserver(update);
            observer.current.observe(node);
        }
    }, []);

    useEffect(() => () => observer.current?.disconnect(), []);

    return [ref, height];
}
