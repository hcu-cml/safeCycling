#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
MODULE_DIR="$ROOT_DIR/graphhopper-safe-cycling"
JAR_PATH="${GRAPHHOPPER_JAR:-$MODULE_DIR/target/graphhopper-safe-cycling-0.1.0-SNAPSHOT.jar}"
CONFIG_PATH="${GRAPHHOPPER_CONFIG:-$ROOT_DIR/config/graphhopper/safe-cycling-germany-web.yml}"
JAVA_XMX="${JAVA_XMX:-16g}"

if [[ ! -f "$JAR_PATH" ]]; then
  echo "GraphHopper jar not found: $JAR_PATH" >&2
  echo "Build it first with: mvn -q -Dmaven.repo.local=.m2 -f graphhopper-safe-cycling/pom.xml package" >&2
  exit 1
fi

if [[ ! -f "$CONFIG_PATH" ]]; then
  echo "GraphHopper config not found: $CONFIG_PATH" >&2
  exit 1
fi

cd "$MODULE_DIR"
exec java "-Xmx$JAVA_XMX" -jar "$JAR_PATH" server "$CONFIG_PATH"
