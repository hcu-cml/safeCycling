#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
MODULE_DIR="$ROOT_DIR/graphhopper-safe-cycling"
JAR_PATH="$MODULE_DIR/target/graphhopper-safe-cycling-0.1.0-SNAPSHOT.jar"
OSM_PATH="${OSM_PATH:-$ROOT_DIR/data/hamburg-260411.osm.pbf}"
GRAPH_CACHE="${GRAPH_CACHE:-$ROOT_DIR/graphhopper-cache/hamburg-safe-cycling-export-directional}"
COEFFICIENTS="${COEFFICIENTS:-$ROOT_DIR/config/graphhopper/safe_cycling_coefficients.json}"
OUTPUT="${OUTPUT:-$ROOT_DIR/created_networks/hamburg_safe_edges.geojsonl}"
DATASET_ID="${DATASET_ID:-hamburg-260411-safe-cycling-v1}"
SCOPE="${SCOPE:-hamburg}"
JAVA_XMX="${JAVA_XMX:-8g}"

if [[ ! -f "$OSM_PATH" ]]; then
  echo "Hamburg PBF not found: $OSM_PATH" >&2
  exit 1
fi

mvn -q -Dmaven.repo.local=.m2 -f "$MODULE_DIR/pom.xml" package

java "-Xmx$JAVA_XMX" \
  -cp "$JAR_PATH:$MODULE_DIR/target/lib/*" \
  org.safecycling.graphhopper.SafeCyclingEdgeExporterCli \
  --osm "$OSM_PATH" \
  --graph-cache "$GRAPH_CACHE" \
  --coefficients "$COEFFICIENTS" \
  --output "$OUTPUT" \
  --dataset-id "$DATASET_ID" \
  --scope "$SCOPE"
