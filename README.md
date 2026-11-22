# Safe Cycling

Code for the paper:

> **Computing safer cycling routes by leveraging volunteered geographic information with empirically retrieved perceived bicycle safety**
> Weilian Li, Jannik Matijevic, Lukas Arzoumanidis, Jan-Henrik Haunert, and Youness Dehbi

The repository turns OpenStreetMap data into a cycling graph whose edges carry a
predicted perceived-safety score. You can then compute shortest, safest and
balanced routes on that graph. It contains:

1. **`safe_cycling` Python package**: builds and scores a cycling network for any
   place OSMnx can geocode and computes routes on it with NetworkX.
2. **GraphHopper backend** (`graphhopper-safe-cycling/`): the same model built into
   a GraphHopper 11 import and weighting, for country-scale routing from an
   `.osm.pbf` file.
3. **Web route planner** (`frontend/` and a small FastAPI adapter): the demo shown in
   Figure 13 of the paper.

See [Run with Docker Compose](docs/PRODUCTION.md#run-with-docker-compose) to start
the Germany-wide web planner.

---

## How the score is computed

- **Lane types.** Each OSM edge is classified as `cycle_lane`, `safety_lane`,
  `separated_lane`, `shared_lane`, `independent_lane`, `push_lane` or `banned_lane`.
- **Indicators.** Four indicators are derived from OSM tags: speed limit
  (`maxspeed_score`), number of lanes (`lane_score_normalized`), on-street parking
  (`has_parking`) and street intersection (`is_crossing`, edges within 20 m of a
  `highway=crossing` node).
- **Model.** A pooled lane-by-indicator OLS (20 parameters: one intercept and four
  slopes per lane type) is fitted to the 100 rated street scenes in
  `data/model/adjustment_training_data.csv`. For the four modelled lane types, the
  prediction is clipped to `[0, 1]` and stored as `adjusted_score`. Higher means
  *less* safe.
- **Fixed scores.** Independent lanes get `0`, banned lanes get `1`. Push lanes stay
  in the graph but are excluded from cycling routes (Python) or penalised ×1000
  (GraphHopper).
- **Routing weights** for an edge of length *L* and score ω:

  | Route | Python `--weight` | GraphHopper `x`, `y` | Edge cost |
  |---|---|---|---|
  | Shortest | `length` | `1, 0` | *L* |
  | Balanced | `adjusted_score_length` | `1, 1` | *L* · (1 + ω) |
  | Safest | `adjusted_score` | `0, 1` | *L* · ω with a small length tie-breaker |

  In GraphHopper, `x` scales the length term and `y` scales the safety term.

---

## Repository layout

| Path | Contents |
|---|---|
| `src/safe_cycling/` | Python package: `retrieval/` (OSMnx download), `processing/` (cleaning, lane classification, crossings), `analysis/` (pooled OLS and network statistics), `routing/` (NetworkX routes), `graphhopper/` (Python copy of the GraphHopper scoring), `api/` (FastAPI adapter for the web planner), `cli.py` |
| `src/safe_cycling/analysis/adjustment_models.pkl` | Fitted pooled OLS, refitted automatically if the training CSV or the installed scikit-learn version changes |
| `data/model/adjustment_training_data.csv` | The 100 rated scenes: lane type, four indicators, mean perceived-unsafety score |
| `config/network.ini`, `config/osmnx_tags.json` | Settings for the Python pipeline |
| `config/graphhopper/` | GraphHopper YAML and the exported model coefficients |
| `graphhopper-safe-cycling/` | Java module: tag parser, encoded values, weighting, route API, edge exporter |
| `scripts/graphhopper/export_coefficients.py` | Writes the coefficients JSON from the model pickle |
| `scripts/production/` | Start scripts and a smoke check for GraphHopper and FastAPI |
| `frontend/` | React and Leaflet route planner |
| `data/boundaries/` | Germany boundary, used by the web planner's FastAPI adapter |
| `docs/PRODUCTION.md` | Running the full web stack for Germany |
| `tests/` | Python tests, including checks that the Python and GraphHopper scoring agree |

---

## Install

Python 3.11 or newer:

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -e ".[network]"
```

| Extra | Use |
|---|---|
| `network` | Python pipeline and routing (OSMnx, GeoPandas, scikit-learn) |
| `coefficients` | Only exporting coefficients for GraphHopper |
| `webapp` | FastAPI adapter for the web planner |
| `all` / `dev` | Everything, plus pytest, ruff and black for `dev` |

`uv sync --extra all --extra dev` works too, using the included `uv.lock`.

For local builds, use JDK 17+, Maven 3.9+, and Node.js 22 for the web planner.

---

## 1. Python: build a scored network and compute routes

Build and score the network for the place in `config/network.ini`, or any other place:

```bash
safe-cycling analyze
safe-cycling analyze --location "Hamburg, Germany"
```

This writes `created_networks/<place>_bike_network_scored.gpkg` with an edge layer
(`bike_network_scored`: lane type, indicators, `adjusted_score`) and a node layer,
plus `created_networks/<place>_network_statistics.csv`.

By default, edges are split at the 20 m crossing buffers as in the paper. Pass
`--unsplit` to keep the original OSM edges and use a length-weighted crossing share
instead. That is what the GraphHopper backend does.

Compute a route between two points (`lat,lon`) on a network you have already built.
Without `--location`, the place from the config is used:

```bash
safe-cycling route --start "50.7254,7.0911" --end "50.7265,7.1262" --weight adjusted_score_length
```

Routes are written to `routes/route_<weight>.gpkg`, and their length and score
statistics are printed. To compute all three routes as part of `analyze`, set
`calculate_routes = True` in the `[Routing]` section.

The same steps from Python:

```python
from safe_cycling import load_config
from safe_cycling.analysis import Adjustment
from safe_cycling.processing import BikeNetworkCleaner, InfrastructureClassifier
from safe_cycling.retrieval import BikeNetworkRetriever

config = load_config("config/network.ini")
config.location.location = "Münster, Germany"

retriever = BikeNetworkRetriever(config=config)
nodes, edges = retriever.graph_to_gdfs(retriever.get_bike_network(simplify=True))
edges = BikeNetworkCleaner(config=config).clean_edges(edges)
edges = InfrastructureClassifier(config=config).classify_infrastructure(edges, nodes)
edges = Adjustment(config=config).adjust_scores(edges)  # adds adjusted_score
```

---

## 2. GraphHopper backend

The Java module computes the same lane types, indicators and scores during
GraphHopper's OSM import. It stores separate forward and reverse scores per edge and
routes with the weights in the table above.

```bash
mvn -q -Dmaven.repo.local=.m2 -f graphhopper-safe-cycling/pom.xml package
```

`config/graphhopper/safe-cycling-germany-web.yml` expects
`data/germany-latest.osm.pbf` (from Geofabrik, for example). To use another region,
change `datareader.file` and `graph.location`. Then start the server:

```bash
scripts/production/start_graphhopper_germany.sh   # http://127.0.0.1:8989
```

The first start imports the PBF and can take a while (Germany needs about 16 GB of
heap). Request a route:

```bash
curl -s -X POST http://127.0.0.1:8989/api/route \
  -H 'Content-Type: application/json' \
  -d '{"start_lat": 53.5530, "start_lon": 10.0066, "end_lat": 53.5503, "end_lon": 9.9930, "x": 1, "y": 1}'
```

`POST /api/compare` takes the same start and end and returns the shortest, balanced
and safest routes as one GeoJSON FeatureCollection.

See [graphhopper-safe-cycling/README.md](graphhopper-safe-cycling/README.md) for the
module internals and for exporting every scored edge as GeoJSON.

### After retraining the model

GraphHopper reads the coefficients from
`config/graphhopper/safe_cycling_coefficients.json`, not from the pickle. If you
change `data/model/adjustment_training_data.csv`, refit the pickle and export the
coefficients again:

```bash
python -c "from safe_cycling import load_config; from safe_cycling.analysis import Adjustment; Adjustment(load_config('config/network.ini')).fit()"
python scripts/graphhopper/export_coefficients.py
```

Then delete the graph cache (`graphhopper-cache/`) so the next start reimports with
the new scores.

---

## 3. Web route planner (optional)

The React planner talks to a small FastAPI adapter on `:8000`. The adapter forwards
routing requests to GraphHopper and adds geocoding and the Germany boundary.

To run the whole stack together, follow the
[Docker Compose instructions](docs/PRODUCTION.md#run-with-docker-compose).
For a native development setup:

```bash
pip install -e ".[webapp]"
scripts/production/start_graphhopper_germany.sh   # terminal 1
scripts/production/start_fastapi.sh               # terminal 2
cd frontend && npm install && npm run dev         # terminal 3, http://localhost:5173
```

[docs/PRODUCTION.md](docs/PRODUCTION.md) covers environment variables, reimporting
and troubleshooting.

---

## Tests

```bash
pytest
ruff check src tests scripts
mvn -q -Dmaven.repo.local=.m2 -f graphhopper-safe-cycling/pom.xml test
npm --prefix frontend run build
```

---

## License and data

The code is MIT licensed. See [LICENSE](LICENSE). Networks are built from
OpenStreetMap data, © OpenStreetMap contributors, under the ODbL.
See [OpenStreetMap copyright](https://www.openstreetmap.org/copyright).
The Germany boundary has separate attribution and terms.
See [data/boundaries/README.md](data/boundaries/README.md).
