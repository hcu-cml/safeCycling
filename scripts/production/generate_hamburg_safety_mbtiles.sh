#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
INPUT="$ROOT_DIR/created_networks/hamburg_safe_edges.geojsonl"
OUTPUT="$ROOT_DIR/created_networks/hamburg_safe_edges.mbtiles"
MIN_ZOOM="${MIN_ZOOM:-15}"
MAX_ZOOM="${MAX_ZOOM:-18}"

if ! command -v tippecanoe >/dev/null 2>&1; then
  echo "tippecanoe is required. Install it with: brew install tippecanoe" >&2
  exit 1
fi

if [[ ! -f "$INPUT" ]]; then
  echo "Missing input GeoJSONL: $INPUT" >&2
  echo "Run scripts/production/export_safety_edges_hamburg.sh first." >&2
  exit 1
fi

tippecanoe \
  --force \
  -o "$OUTPUT" \
  -l safety_edges \
  -Z "$MIN_ZOOM" \
  -z "$MAX_ZOOM" \
  --drop-densest-as-needed \
  --extend-zooms-if-still-dropping \
  "$INPUT"

sqlite3 "$OUTPUT" "select name, value from metadata where name in ('minzoom','maxzoom','bounds','center') order by name;"
sqlite3 "$OUTPUT" "select zoom_level, count(*) from tiles group by zoom_level order by zoom_level;"
