import { useEffect, useRef, useState } from 'react';
import { TileLayer, useMap } from 'react-leaflet';
import { BASEMAP_ATTRIBUTION, loadBasemapStyle } from './mapStyle';

// Only used if the vector base map can't start (e.g. no WebGL2 support).
const FALLBACK_TILES = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png';
const FALLBACK_ATTRIBUTION = '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener noreferrer">OpenStreetMap</a> contributors';

/**
 * OpenFreeMap vector base map rendered by MapLibre GL inside Leaflet.
 * MapLibre is loaded lazily; a theme change swaps the style in place.
 */
export default function BaseMapLayer({ mode }) {
    const map = useMap();
    const modeRef = useRef(mode);
    const syncRef = useRef(null);
    const [failed, setFailed] = useState(false);

    useEffect(() => {
        let cancelled = false;
        let layer = null;
        let appliedMode = null;

        // Apply the style for the latest requested mode (latest wins).
        const syncStyle = async () => {
            const wanted = modeRef.current;
            if (!layer || appliedMode === wanted) return;
            const style = await loadBasemapStyle(wanted);
            if (cancelled || !layer || modeRef.current !== wanted) return;
            layer.getMaplibreMap()?.setStyle(style);
            appliedMode = wanted;
        };

        (async () => {
            let created = null;
            try {
                const initialMode = modeRef.current;
                const [{ createMapLibreLayer }, style] = await Promise.all([
                    import('./maplibreLayer'),
                    loadBasemapStyle(initialMode),
                ]);
                if (cancelled) return;
                created = createMapLibreLayer({
                    style,
                    attributionControl: { customAttribution: BASEMAP_ATTRIBUTION },
                });
                created.addTo(map);
                layer = created;
                appliedMode = initialMode;
                syncRef.current = syncStyle;
                syncStyle();
            } catch (err) {
                if (cancelled) return;
                console.warn('Vector base map unavailable, falling back to raster tiles.', err);
                if (created) {
                    try {
                        map.removeLayer(created);
                    } catch {
                        // The layer failed half-way through onAdd; nothing left to clean up.
                    }
                }
                setFailed(true);
            }
        })();

        return () => {
            cancelled = true;
            syncRef.current = null;
            if (layer) map.removeLayer(layer);
            layer = null;
        };
    }, [map]);

    useEffect(() => {
        modeRef.current = mode;
        syncRef.current?.();
    }, [mode]);

    if (failed) {
        return <TileLayer url={FALLBACK_TILES} attribution={FALLBACK_ATTRIBUTION} maxZoom={19} />;
    }
    return null;
}
