# Production Backend

This document covers the Germany-wide production backend.

## Components

| Component | Location |
|-----------|----------|
| Java GraphHopper service | `graphhopper-safe-cycling/` |
| FastAPI adapter | `src/safe_cycling/api/routing_server.py` |
| React frontend | `frontend/` |
| Germany config | `config/graphhopper/safe-cycling-germany-web.yml` |
| Coefficients | `config/graphhopper/safe_cycling_coefficients.json` |
| Germany boundary | `data/boundaries/germany_vg250_sta.geojson` |

## Runtime Flow

```text
data/germany-latest.osm.pbf
  -> GraphHopper import using safe-cycling encoded values
  -> graphhopper-cache/germany-latest-safe-cycling-web-directional
  -> Java API on 127.0.0.1:8989 (admin on 127.0.0.1:8990)
  -> FastAPI adapter on 127.0.0.1:8000
  -> React frontend on :5173 (Vite proxies /api to :8000)
```

All three services bind to loopback by default. For public exposure, put a
reverse proxy (TLS, request-size and rate limits) in front of FastAPI and
serve the built frontend from it; never expose GraphHopper directly.

## Run with Docker Compose

Docker Compose builds the React frontend, FastAPI adapter and GraphHopper.
Nginx serves the frontend and proxies same-origin requests to `/api/`.
The demo listens at `http://127.0.0.1:8080`. FastAPI and GraphHopper use private
container networking.

Create `graphhopper-cache/` before starting. The stack reuses a compatible
`graphhopper-cache/germany-latest-safe-cycling-web-directional/` directory if
one exists. For a fresh import, put the Germany OSM extract at
`data/germany-latest.osm.pbf`. The extract is available from [Geofabrik](https://download.geofabrik.de/europe/germany.html).
The import writes to the mounted cache directory,
which persists when the containers are removed. Importing Germany takes time.
The Java heap limit defaults to 16 GB. Give Docker more memory than the heap
limit to leave room for the JVM, the other services and the VM itself.
With an existing Germany graph and an 8 GB Docker Desktop VM, the demo was
tested with `JAVA_XMX=6400m`. For that setup, prefix the start command with
`JAVA_XMX=6400m`.

```bash
mkdir -p graphhopper-cache
docker compose up --build -d --wait --wait-timeout 7200
WEB_BASE_URL=http://127.0.0.1:8080 scripts/production/smoke_check.sh
docker compose down
```

The smoke check uses the same Nginx entry point as the browser. It also loads
the built JavaScript entry file and verifies that the API can reach GraphHopper.
Use `docker compose logs -f graphhopper` to follow a first import.
Set `SAFE_CYCLING_WEB_PORT` to change the local port. Set
`GRAPHHOPPER_DATA_DIR` or `GRAPHHOPPER_CACHE_DIR` to mount a different directory,
or `JAVA_XMX` to change the heap limit. Keep the cache directory exclusive to
one GraphHopper instance while it is running.

## Build

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -e .[webapp]

mvn -q -Dmaven.repo.local=.m2 -f graphhopper-safe-cycling/pom.xml package

cd frontend
npm install
npm run build
cd ..
```

## Run

Terminal 1:

```bash
scripts/production/start_graphhopper_germany.sh
```

Terminal 2:

```bash
scripts/production/start_fastapi.sh
```

`start_fastapi.sh` and `smoke_check.sh` use `$PYTHON` if set, otherwise
`.venv/bin/python` if it exists, otherwise `python3` from `PATH`.

Terminal 3:

```bash
cd frontend
npm run dev
```

## Check

```bash
scripts/production/smoke_check.sh
```

The smoke check runs every check (it does not stop at the first failure),
prints the duration of each, and exits non-zero if any failed:

- GraphHopper health, FastAPI health (`status: ok`, `graphhopper: ok`)
- `/api/countries`, `/api/country` (response keys)
- a short Hamburg route, Berlin to Hamburg, and all three comparison presets on
  a short Hamburg route and Berlin to Munich (~504 km straight-line)
- error contract: Helgoland -> Cuxhaven must return `404 no_route`, a Paris
  start point `422 outside_area` (`point: start`), and off-slider `x`/`y`
  `422 invalid_input`
- `/api/reverse` for central Hamburg (calls Photon via the adapter)

## API Error Contract

Every FastAPI error response is JSON with a string `detail` that is safe to
show to users:

```json
{"detail": "The end point is outside the supported area (Germany).", "code": "outside_area", "point": "end"}
```

`point` (`start` | `end`) is only present when the error concerns one route
point. Request validation errors additionally carry an `errors` list
(`loc`, `msg`, `type`).

| Code | HTTP | Meaning |
|------|------|---------|
| `invalid_input` | 422 | Malformed request: coordinates out of range, non-finite numbers, `x`/`y` not on the slider line (`x = 1, 0 <= y <= 1` or `y = 1, 0 <= x <= 1`), unknown country. GraphHopper's `400 invalid_input` is mapped to 422. |
| `outside_area` | 422 | Start or end is not on German land (full-resolution VG250 land boundary, 0.0015 deg tolerance, roughly 100-170 m). Checked by FastAPI before calling GraphHopper. |
| `point_not_found` | 422 | GraphHopper found no cyclable road near the point. |
| `route_too_long` | 422 | Beeline distance between start and end exceeds the configured limit (1,000 km by default). |
| `no_route` | 404 | Both points snapped, but they are not connected (e.g. islands). |
| `timeout` | 504 | GraphHopper reached the search time or node limit, or did not answer within the adapter read timeout. |
| `busy` | 503 | GraphHopper's concurrency limit was hit, the adapter's connection pool is exhausted, or the Nominatim rate limit queue is full. |
| `upstream_unavailable` | 503 | GraphHopper (or the geocoder) is unreachable (connection refused or connect timeout) or not configured. |
| `internal_error` | 500 | Unexpected failure; details are only in the server log. |
| `not_found` | 404 | Unknown path or unsupported country on `/api/country`. |

GraphHopper codes are passed through 1:1. Older GraphHopper builds that still
return `{"error": "..."}` are mapped by status: 404 -> `no_route` (or
`point_not_found` for "Cannot find point N"), other 4xx -> `invalid_input`,
503 -> `busy`, 504 -> `timeout`, 5xx -> `internal_error`. Raw upstream bodies,
stack traces and socket errors are never returned to the client.

## Limits and Timeouts

| Where | Limit |
|-------|-------|
| GraphHopper (Java) | 1,000 km straight-line limit, 50 s or 30 million nodes per search, and at most four searches at once. `/api/compare` computes three presets in parallel. |
| FastAPI -> GraphHopper | One shared keep-alive HTTP client. Read timeouts are 60 s for `/api/route`, 65 s for `/api/compare`, and 2 s for the health ping. The connect timeout is 5 s. |
| FastAPI -> Photon/Nominatim | 5 s timeout, results cached for 10 minutes (LRU, 512 entries). Nominatim is only used when the request sets `fallback=1` (the frontend does this on Enter, never while typing) and is throttled to 1 request/second per process. |

`GET /api/health` pings GraphHopper and returns HTTP 200 with
`{"status": "ok", "graphhopper": "ok", ...}`, or HTTP 503 with
`{"status": "degraded", "graphhopper": "unreachable", ...}`.

## Germany Boundary Payload

`/api/country` keeps its keys (`country`, `city`, `centre`, `bbox`, `polygon`,
`boundary`). `boundary` is a FeatureCollection with one MultiPolygon built at
startup from the VG250 **land** features (`gf` 3/4; water areas `gf` 1/2 such
as coastal waters and Lake Constance are dropped), simplified with a 0.001 deg
tolerance and rounded to 5 decimals (74k -> 10k vertices). The payload is
serialized once and served pre-gzipped:

| Payload | Raw | gzip |
|---------|-----|------|
| Before (VG250 file as-is) | 2,174,332 B | 557,633 B |
| After | ~175 kB | ~55 kB |

Route-point validation uses the full-resolution land geometry with a small
tolerance (`BOUNDARY_VALIDATION_TOLERANCE_DEG`) that is larger than the display
simplification, so every point inside the boundary drawn on the map is
accepted.

## Privacy

- The uvicorn access log is on by default with query strings stripped, so
  geocoding queries and coordinates are not logged. `FASTAPI_ACCESS_LOG=0`
  disables it completely. Application logs never contain queries or
  coordinates at the default `INFO` level.
- Reverse geocoding goes through `GET /api/reverse?lat=&lon=` so browsers do
  not contact Photon directly.
- Operators using the public Nominatim/Photon instances must follow their
  usage policies: set `GEOCODER_USER_AGENT` to identify the deployment and
  include a contact (URL or email), e.g.
  `GEOCODER_USER_AGENT="SafeCyclingRouting/1.0 (+https://your-site.example/contact)"`.

## Environment Variables

All variables have sensible defaults. Override them when your setup differs.

| Variable | Default | Used by |
|----------|---------|---------|
| `GRAPHHOPPER_JAR` | `graphhopper-safe-cycling/target/graphhopper-safe-cycling-0.1.0-SNAPSHOT.jar` | `start_graphhopper_germany.sh` |
| `GRAPHHOPPER_CONFIG` | `config/graphhopper/safe-cycling-germany-web.yml` | `start_graphhopper_germany.sh` |
| `JAVA_XMX` | `16g` | `start_graphhopper_germany.sh` |
| `PYTHON` | `.venv/bin/python`, else `python3` | `start_fastapi.sh`, `smoke_check.sh` |
| `GRAPHHOPPER_BASE_URL` | `http://127.0.0.1:8989` | `start_fastapi.sh`, FastAPI adapter |
| `GRAPHHOPPER_TIMEOUT_SECONDS` | `60` | FastAPI adapter (legacy; sets the route timeout) |
| `GRAPHHOPPER_ROUTE_TIMEOUT_SECONDS` | `GRAPHHOPPER_TIMEOUT_SECONDS` or `60` | FastAPI adapter |
| `GRAPHHOPPER_COMPARE_TIMEOUT_SECONDS` | route timeout + 5 (`65`) | FastAPI adapter |
| `GRAPHHOPPER_HEALTH_TIMEOUT_SECONDS` | `2` | FastAPI adapter (`/api/health`) |
| `FASTAPI_HOST` | `127.0.0.1` | `start_fastapi.sh`, `routing_server.py --host` |
| `FASTAPI_PORT` | `8000` | `start_fastapi.sh`, `routing_server.py --port` |
| `FASTAPI_ACCESS_LOG` | `1` (on, query strings stripped) | FastAPI adapter |
| `LOG_LEVEL` | `INFO` | FastAPI adapter (`routing_server.py`) |
| `CORS_ALLOW_ORIGINS` | `http://localhost:5173,http://127.0.0.1:5173` | FastAPI adapter (comma-separated allowlist; `*` allows all) |
| `GERMANY_BOUNDARY_GEOJSON` | `data/boundaries/germany_vg250_sta.geojson` | FastAPI adapter |
| `BOUNDARY_DISPLAY_TOLERANCE_DEG` | `0.001` | FastAPI adapter (boundary simplification for `/api/country`) |
| `BOUNDARY_VALIDATION_TOLERANCE_DEG` | `0.0015` | FastAPI adapter (`outside_area` tolerance) |
| `GEOCODER_USER_AGENT` | `SafeCyclingRoutingApp/1.0` | FastAPI adapter (add a contact for public Photon/Nominatim) |
| `GEOCODER_LANG` | `en` | FastAPI adapter (`default`, `de`, `en`, `fr`) |
| `GEOCODER_TIMEOUT_SECONDS` | `5` | FastAPI adapter |
| `GEOCODER_CACHE_TTL_SECONDS` | `600` | FastAPI adapter |
| `GEOCODER_CACHE_SIZE` | `512` | FastAPI adapter |
| `PHOTON_BASE_URL` | `https://photon.komoot.io` | FastAPI adapter |
| `NOMINATIM_BASE_URL` | `https://nominatim.openstreetmap.org` | FastAPI adapter |
| `NOMINATIM_MIN_INTERVAL_SECONDS` | `1` | FastAPI adapter (clamped to >= 1 for the public instance) |
| `FASTAPI_BASE_URL` | `http://127.0.0.1:8000` | `smoke_check.sh` |
| `WEB_BASE_URL` | unset | `smoke_check.sh` tests the containerized web entry point when set |

See `.env.example` in the repository root for a template.

## Reimport Rules

Delete or move the GraphHopper cache before reimporting when any of these
change:

- import or encoded-value settings in `config/graphhopper/safe-cycling-germany-web.yml`
- `config/graphhopper/safe_cycling_coefficients.json`
- Java import/tag parsing logic
- Java encoded values
- the Germany PBF

The cache is intentionally ignored by git.
Changes to search limits only require a GraphHopper restart.

## Troubleshooting

| Symptom | Likely cause | Fix |
|---------|-------------|-----|
| `GraphHopper jar not found` | Java module not built | Run `mvn … package` (see Build above) |
| `Address already in use :8989` | Previous GH process still running | Kill it or change port in the YAML |
| `Address already in use :8000` | Previous FastAPI still running | Kill it or set `FASTAPI_PORT` |
| Stale routes after model change | Graph cache uses old scores | Delete `graphhopper-cache/` and reimport |
| `germany_vg250_sta.geojson not found` | Boundary file missing | See `data/boundaries/README.md` for fetch command |
| `no_route` on short routes | PBF outdated or cache stale | Redownload PBF and reimport |
| `/api/health` returns 503 `degraded` | GraphHopper not running or still importing | Check Terminal 1; `curl 127.0.0.1:8989/api/health` |
| Frontend on another origin gets CORS errors | Origin not in allowlist | Add it to `CORS_ALLOW_ORIGINS` |
| Every route returns `upstream_unavailable` | `GRAPHHOPPER_BASE_URL` unset or wrong | Set it or use `start_fastapi.sh` |

## Logs

- **GraphHopper**: logs to stdout. The first import prints progress lines for
  each import stage. Look for `Loaded graph … nodes … edges` to confirm a
  successful start.
- **FastAPI**: logs to stdout via Python logging. Set `LOG_LEVEL=DEBUG` for
  verbose output (this includes upstream GraphHopper error messages, which may
  contain coordinates). Upstream failures are logged as e.g.
  `GraphHopper route returned HTTP 404 -> no_route` or
  `GraphHopper route unreachable: ConnectError`.
