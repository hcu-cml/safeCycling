# GraphHopper Safe Cycling Module

This module anchors the Java side of the GraphHopper migration. It contains
the Safe Cycling GraphHopper import hooks, coefficient scoring, crossing-node
exposure handling, custom weighting, route-stat aggregation, and web entry
points.

Pinned GraphHopper version target: `11.0`.

## Import Shape

```text
OSM PBF
  -> GraphHopper import with safe-cycling encoded values
  -> traversed crossing-node exposure from node_tags and point_list
  -> coefficient scoring into base adjusted_score and crossing score delta
  -> graph cache
  -> Safe Cycling GraphHopper HTTP service
  -> existing FastAPI adapter
```

## Commands

Compile and test the module:

```bash
mvn -q -Dmaven.repo.local=.m2 test
```

Build the packaged GraphHopper web app:

```bash
cd graphhopper-safe-cycling
mvn -q -Dmaven.repo.local=.m2 package
```

Run the packaged web app with the Germany config:

```bash
cd graphhopper-safe-cycling
java -Xmx16g -jar target/graphhopper-safe-cycling-0.1.0-SNAPSHOT.jar server \
  ../config/graphhopper/safe-cycling-germany-web.yml
```

This starts the Safe Cycling API on `http://127.0.0.1:8989/api/*` and
uses Dropwizard/GraphHopper web packaging, static map assets, CORS, and the
GraphHopper health check. It intentionally uses
separate `graphhopper-cache/*-web-directional` paths, because
GraphHopper hashes the YAML profile differently from the lightweight
CLI-created profile. The `directional` suffix matters: safe-cycling encoded
values now store separate forward and reverse scores, so older non-directional
graph caches must not be reused. The Germany PBF is about 4.4 GB, so the first
Germany startup is an import job.

Both the API port (8989) and the Dropwizard admin port (8990, unauthenticated
tasks and metrics) bind to `127.0.0.1` via `bind_host` (GraphHopper's
Dropwizard config uses snake_case keys).

For the local production flow from the repository root, prefer the startup
scripts:

```bash
scripts/production/start_graphhopper_germany.sh
scripts/production/start_fastapi.sh
scripts/production/smoke_check.sh
```

## HTTP API

`POST /api/route` takes `start_lat`, `start_lon`, `end_lat`, `end_lon`
(numbers; lat in [-90, 90], lon in [-180, 180]) and optional `x`, `y` and
`debug_details`. `x`/`y` must lie on the slider segments: `x = 1` with
`0 <= y <= 1` (fastest to balanced) or `y = 1` with `0 <= x <= 1` (balanced to
safest), tolerance 1e-9. Missing `x`/`y` default to the balanced corner
`x = 1, y = 1`; the weighting factory and the CLI use the same default.
`POST /api/compare` takes the same points and returns the fastest
(`x=1,y=0`), balanced (`x=1,y=1`) and safest (`x=0,y=1`) routes, computed in
parallel. `GET /api/health` reports readiness. Success bodies are GeoJSON
`Feature` / `FeatureCollection` objects.

Errors are returned as `{"message": "...", "code": "...", "point": "start"|"end"}`
(`point` only for `point_not_found`):

| code | HTTP | when |
| --- | --- | --- |
| `invalid_input` | 400 | malformed JSON, missing/non-numeric/out-of-range fields, x/y off the slider segments |
| `point_not_found` | 422 | start or end could not be snapped to the cycling network |
| `route_too_long` | 422 | straight-line distance above `routing.non_ch.max_waypoint_distance` |
| `no_route` | 404 | no connection between the points |
| `timeout` | 504 | search hit `routing.timeout_ms` or `routing.max_visited_nodes` |
| `busy` | 503 | no free search slot within `safe_cycling.busy_wait_ms` |
| `internal_error` | 500 | anything else (details only in the server log) |

## Search Limits

CH and LM are disabled, so every request is a flexible bidirectional A* search
on the full graph. `SafeCyclingWeighting.calcMinWeightPerDistance()` returns an
admissible lower bound of weight per metre for the requested slider position
(about `0.99` for `x = 1`, `0.99 * x` for `y = 1`), which keeps the A* beeline
heuristic active without changing the optimal route. The Germany config sets:

```yaml
routing.timeout_ms: 50000                     # below the FastAPI adapter's 60 s timeout
routing.non_ch.max_waypoint_distance: 1000000 # metres, start/end beeline
routing.max_visited_nodes: 30000000           # memory guard
safe_cycling.max_concurrent_searches: 4      # a compare uses 3 slots
safe_cycling.busy_wait_ms: 2000
```

## Coefficient Config

The regression model coefficients are stored at
`config/graphhopper/safe_cycling_coefficients.json`. If the sklearn model pickle
changes, regenerate the JSON:

```bash
python scripts/graphhopper/export_coefficients.py \
  --model-path src/safe_cycling/analysis/adjustment_models.pkl \
  --output config/graphhopper/safe_cycling_coefficients.json
```

An example structure is provided at
`config/graphhopper/safe_cycling_coefficients.example.json`.

The loader rejects configs whose clamp range would overflow the score encoded
values (clamp minimum >= 0, maximum below 1.048575, range at most 1.0 because
`safe_cycling_crossing_score_delta` stores [-1, 1.097]), and the import
rejects `safe_cycling.lane_score_normalization_max` below 7.6294 (lane counts
go up to 8 and the normalized lane score stores at most 1.048575).

## GraphHopper Hooks

The Java classes in `src/main/java/org/safecycling/graphhopper` include a
GraphHopper `TagParser`, `ImportRegistry` wrapper, `Weighting`, route-stat
aggregation, a lightweight JDK HTTP service, and a packaged GraphHopper web
application.

The web application entry point is:

```text
org.safecycling.graphhopper.SafeCyclingGraphHopperWebApplication
```

The lightweight HTTP service entry point remains useful for debugging:

```text
org.safecycling.graphhopper.SafeCyclingGraphHopperHttpServer
```

## Tests

Run Java tests:

```bash
cd graphhopper-safe-cycling
mvn -q -Dmaven.repo.local=.m2 test
```

Tests cover coefficient parsing, score calculation, encoded-value limits, the
weighting formula and its A* lower bound, tag processing, the web config,
input validation, error mapping and the parallel compare endpoint.

Tag processing intentionally differs from the Python research pipeline
(`src/safe_cycling/processing/*`), which reproduces the paper: German implicit
and zone maxspeeds (`DE:zone30`, `DE:urban`, `walk`, `50 km/h`, ...) are
parsed, unknown maxspeed strings count as a missing tag, `bicycle=dismount`
and pedestrian zones without cycling permission are push lanes. These changes
only take effect after the next graph import.

## Export Safety Edges

`SafeCyclingEdgeExporterCli` writes one direction-aware GeoJSON feature per
accessible GraphHopper edge, including the adjusted score, lane classification,
crossing exposure, and edge identifiers. The production helper uses the
Hamburg PBF and graph-cache defaults:

```bash
scripts/production/export_safety_edges_hamburg.sh
scripts/production/generate_hamburg_safety_mbtiles.sh
```

The MBTiles step requires Tippecanoe. The Germany YAML can also be passed to
the exporter CLI with `--config` when a Germany graph cache is available.
