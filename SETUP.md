# Setting up the Safe Cycling route planner

This guide is for whoever installs the web route planner on a server. It
uses Docker Compose and needs no Java, Python or Node.js on the host.

```text
browser ──> web (nginx + React app, port 8080)
              └─/api/─> api (FastAPI)
                          └─> graphhopper (routing on the Germany graph)
```

Only `web` is published, and only on `127.0.0.1:8080`. `api` and `graphhopper`
talk over a private Docker network.

## 1. Requirements

| | |
|---|---|
| Software | Docker Engine with Docker Compose v2 (tested with Docker 29.4, Compose 5.1). Linux, macOS or Windows, amd64 or arm64. |
| RAM | 12 GB or more with the prebuilt graph. About 20 GB to import the graph yourself (see 3b). |
| Disk | About 5 GB: graph 3.5 GB, images about 0.7 GB, plus build cache. |
| Network | Internet access during the build (Docker Hub, Maven Central, npm, PyPI). At runtime, the API calls the public Photon/Nominatim geocoders, and browsers load map tiles from OpenFreeMap (`tiles.openfreemap.org`). |

## 2. Configure

Create a `.env` file in this folder. Docker Compose reads it automatically.

```bash
GEOCODER_USER_AGENT="SafeCyclingRouting/1.0 (+mailto:it@your-organisation.example)"
JAVA_XMX=8g
```

| Variable | Default | Meaning |
|---|---|---|
| `GEOCODER_USER_AGENT` | `SafeCyclingRoutingApp/1.0` | Identifies your deployment to Photon/Nominatim. Their usage policies require a contact (URL or email), so set this. |
| `JAVA_XMX` | `16g` | Java heap for GraphHopper. `8g` is enough with a prebuilt graph; use `16g` for an import. Keep it below the memory Docker can use. |
| `SAFE_CYCLING_WEB_PORT` | `8080` | Host port of the planner (always bound to `127.0.0.1`). |
| `GRAPHHOPPER_CACHE_DIR` | `./graphhopper-cache` | Folder that holds the graph. |
| `GRAPHHOPPER_DATA_DIR` | `./data` | Folder that holds the `.osm.pbf` for an import. |

Only these variables are passed to the containers. The other variables in
`.env.example` are for running the services without Docker.

## 3. Start

### 3a. With the prebuilt graph

Check that the graph folder is there:

```bash
ls graphhopper-cache/germany-latest-safe-cycling-web-directional
```

If you received the graph as a separate `.tar.gz`, unpack it first:

```bash
mkdir -p graphhopper-cache
tar -xzf germany-latest-safe-cycling-web-directional_*.tar.gz -C graphhopper-cache
```

Then build and start:

```bash
docker compose up --build -d --wait --wait-timeout 1800
```

The first build takes a few minutes. Afterwards GraphHopper loads the graph in
seconds and all three containers report `healthy`.

### 3b. Without a graph: import it yourself

Download the Germany extract from
[Geofabrik](https://download.geofabrik.de/europe/germany.html) (about 5 GB) to
`data/germany-latest.osm.pbf`. Then start as above with `JAVA_XMX=16g` and a
longer timeout:

```bash
mkdir -p graphhopper-cache
docker compose up --build -d --wait --wait-timeout 7200
docker compose logs -f graphhopper
```

The first start imports the extract into `graphhopper-cache/` (on a laptop
this took about 10 minutes and about 9 GB of heap). Later starts reuse it.
You can delete the `.osm.pbf` once the import has finished.

## 4. Check

```bash
docker compose ps
curl -s http://127.0.0.1:8080/api/health
```

`/api/health` should return `"status":"ok"` and `"graphhopper":"ok"`. For a full
test (routes, comparison, error cases, geocoding), run the smoke check. It only
needs `python3`:

```bash
WEB_BASE_URL=http://127.0.0.1:8080 scripts/production/smoke_check.sh
```

It ends with `all 12 checks passed`. The planner is at
<http://127.0.0.1:8080> on the server itself.

## 5. Make it reachable for others

The planner listens only on `127.0.0.1`. Put a reverse proxy with HTTPS on
the same host in front of it. Allow at least 75 seconds per request, because
long route comparisons can take up to about 65 seconds.

Caddy (gets certificates automatically):

```text
planner.your-organisation.example {
    reverse_proxy 127.0.0.1:8080
}
```

nginx:

```nginx
server {
    listen 443 ssl;
    server_name planner.your-organisation.example;
    # ssl_certificate / ssl_certificate_key ...

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header Host $host;
        proxy_read_timeout 75s;
    }
}
```

Never expose the `graphhopper` or `api` containers directly. They have no
authentication and are not meant to be public.

## 6. Operate

| Task | Command |
|---|---|
| Status | `docker compose ps` |
| Logs | `docker compose logs -f` (or `... -f graphhopper`, `api`, `web`) |
| Restart | `docker compose restart` |
| Stop for good | `docker compose down` |
| Update the code | Replace the files, then `docker compose up --build -d --wait` |
| Update the graph | `docker compose down`, replace the folder in `graphhopper-cache/` (or delete it and import, see 3b), `docker compose up -d --wait` |

The containers restart automatically after a crash or a server reboot
(`restart: unless-stopped`) until you run `docker compose down`.

The graph must match the code. Rebuild it when the Java module
(`graphhopper-safe-cycling/`), `config/graphhopper/safe-cycling-germany-web.yml`
or `config/graphhopper/safe_cycling_coefficients.json` change, or to get fresher
OSM data. Changes to the React app, the FastAPI adapter or the search limits do
not need a new graph.

## 7. Troubleshooting

| Symptom | Likely cause | Fix |
|---|---|---|
| `docker compose up` fails with a bind mount error | `graphhopper-cache/` or `data/` missing | `mkdir -p graphhopper-cache data` |
| `graphhopper` keeps restarting, log shows `Your specified OSM file does not exist` | No graph in `graphhopper-cache/` and no `.osm.pbf` in `data/` | Check the folder name in 3a, or provide the extract (3b) |
| `graphhopper` is not healthy yet, log shows `start creating graph` | No graph found, so it is importing the `.osm.pbf` | Wait (see 3b), or stop it and add the prebuilt graph (3a) |
| `graphhopper` restarts with exit code 137 or logs `OutOfMemoryError` | Out of memory | Give Docker more memory than `JAVA_XMX`; for an import use `JAVA_XMX=16g` |
| `/api/health` says `degraded` | GraphHopper is still starting or importing | Wait, check `docker compose logs graphhopper` |
| Place search returns nothing | No outbound internet from the `api` container, or Photon/Nominatim rejected the request | Check the network and set `GEOCODER_USER_AGENT` |
| Map stays grey | The browser cannot reach `tiles.openfreemap.org` (or, without WebGL2, `tile.openstreetmap.org`) | Allow it in the proxy or firewall |
| `504 timeout` on very long routes | Search limit reached | Expected for extreme routes; see `docs/PRODUCTION.md` (Limits and Timeouts) |

More detail, including the API error codes and limits, is in
[docs/PRODUCTION.md](docs/PRODUCTION.md).
