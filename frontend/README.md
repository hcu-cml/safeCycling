# Safe Cycling Frontend

React / Vite frontend for the Technical Safe Cycling project. Connects to the
FastAPI adapter on port 8000.

For the full Germany backend setup, see `../docs/PRODUCTION.md`.

## Quick Start

### 1. Start the Backend

From the **repository root** (not this directory):

```bash
source .venv/bin/activate
pip install -e .[webapp]

# Terminal 1: GraphHopper
scripts/production/start_graphhopper_germany.sh

# Terminal 2: FastAPI adapter
scripts/production/start_fastapi.sh
```

### 2. Start the Frontend

```bash
cd frontend
npm install   # first time only
npm run dev
```

The app opens at `http://localhost:5173` and proxies API requests to
`http://localhost:8000` (configured in `vite.config.js`).

## Features

- **Interactive map** — click the map to set the start, then the destination;
  further clicks move the nearer point. Markers can be dragged. Routing is
  limited to Germany.
- **Address search** — suggestions while typing (Photon via the backend);
  press Enter to search more widely (adds the slower Nominatim fallback).
- **Safety vs. speed slider** — the route is recalculated automatically
  shortly after you release the slider or change a point.
- **Route comparison** — fastest, balanced and safest routes side by side;
  select a card to highlight that route on the map.
- **Route statistics** — distance, estimated time and safe-distance share,
  with the model metrics (segments, score sums, exposure, coefficients) under
  “Details”.
- **Light & dark mode** — follows the system setting initially; your choice
  is remembered in the browser.

## Base map

The base map uses [OpenFreeMap](https://openfreemap.org) vector tiles (free,
no API key) rendered with MapLibre GL through
`@maplibre/maplibre-gl-leaflet`: the `positron` style in light mode and the
`dark` style in dark mode. A QGIS-like tone curve (the gamma settings used for
the paper figures) is applied to the style colours at load time
(`src/components/Map/mapStyle.js`). MapLibre is loaded lazily in its own
chunk. If WebGL is unavailable the map falls back to OpenStreetMap raster
tiles.

Attribution: OpenFreeMap, © OpenMapTiles, data © OpenStreetMap contributors.

## Privacy

The Inter font is self-hosted (`@fontsource-variable/inter`); no Google Fonts
requests. Reverse geocoding goes through the backend (`/api/reverse`). The
browser does contact `tiles.openfreemap.org` for map tiles.

## Environment

The Vite dev server proxy is configured in `vite.config.js`. If your FastAPI
adapter runs on a different host/port, update the proxy target there.

## Tech Stack

- React 18 + Vite 5
- Material UI 5
- Leaflet + react-leaflet, MapLibre GL JS (base map)
