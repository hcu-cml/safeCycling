#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# Bind to loopback by default. For public exposure put a reverse proxy (TLS,
# rate limiting) in front instead of binding 0.0.0.0.
HOST="${FASTAPI_HOST:-127.0.0.1}"
PORT="${FASTAPI_PORT:-8000}"
GRAPHHOPPER_BASE_URL="${GRAPHHOPPER_BASE_URL:-http://127.0.0.1:8989}"

# Interpreter: $PYTHON, else the repo virtualenv, else python3 from PATH.
if [[ -n "${PYTHON:-}" ]]; then
  PYTHON_BIN="$PYTHON"
elif [[ -x "$ROOT_DIR/.venv/bin/python" ]]; then
  PYTHON_BIN="$ROOT_DIR/.venv/bin/python"
else
  PYTHON_BIN="python3"
fi

cd "$ROOT_DIR"
export PYTHONPATH="$ROOT_DIR/src${PYTHONPATH:+:$PYTHONPATH}"
exec "$PYTHON_BIN" -m safe_cycling.api.routing_server \
  --host "$HOST" \
  --port "$PORT" \
  --country germany \
  --graphhopper-url "$GRAPHHOPPER_BASE_URL"
