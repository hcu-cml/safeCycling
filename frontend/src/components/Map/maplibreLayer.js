/**
 * MapLibre GL + Leaflet binding. Imported lazily (dynamic import) so the
 * large GL bundle doesn't delay the first paint of the app.
 */
import { setWorkerUrl } from 'maplibre-gl';
import workerUrl from 'maplibre-gl/dist/maplibre-gl-worker.mjs?worker&url';
import { maplibreGL } from '@maplibre/maplibre-gl-leaflet';
import 'maplibre-gl/dist/maplibre-gl.css';

setWorkerUrl(workerUrl);

export function createMapLibreLayer(options) {
    return maplibreGL(options);
}
