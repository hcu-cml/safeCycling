#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
WEB_BASE_URL="${WEB_BASE_URL:-}"
FASTAPI_BASE_URL="${WEB_BASE_URL:-${FASTAPI_BASE_URL:-http://127.0.0.1:8000}}"
GRAPHHOPPER_BASE_URL="${GRAPHHOPPER_BASE_URL:-http://127.0.0.1:8989}"

# Interpreter: $PYTHON, else the repo virtualenv, else python3 from PATH.
if [[ -n "${PYTHON:-}" ]]; then
  PYTHON_BIN="$PYTHON"
elif [[ -x "$ROOT_DIR/.venv/bin/python" ]]; then
  PYTHON_BIN="$ROOT_DIR/.venv/bin/python"
else
  PYTHON_BIN="python3"
fi

"$PYTHON_BIN" - "$FASTAPI_BASE_URL" "$GRAPHHOPPER_BASE_URL" "$WEB_BASE_URL" <<'PY'
import json
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

fastapi_base = sys.argv[1].rstrip("/")
graphhopper_base = sys.argv[2].rstrip("/")
web_base = sys.argv[3].rstrip("/")


class CheckFailed(Exception):
    pass


def _request(url, payload=None, timeout=75):
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    request = urllib.request.Request(
        url,
        data=data,
        headers={"Content-Type": "application/json"} if data else {},
        method="POST" if data else "GET",
    )
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status, json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        try:
            return exc.code, json.loads(body)
        except ValueError:
            return exc.code, {"raw": body[:300]}


def expect_ok(url, payload=None):
    status, body = _request(url, payload)
    if status != 200:
        raise CheckFailed(f"HTTP {status}: {json.dumps(body)[:300]}")
    return body


def expect_error(url, payload, status, code, point=None):
    actual_status, body = _request(url, payload)
    if actual_status != status or body.get("code") != code:
        raise CheckFailed(
            f"expected HTTP {status} code={code}, got HTTP {actual_status} "
            f"code={body.get('code')!r} detail={body.get('detail')!r}"
        )
    if not isinstance(body.get("detail"), str):
        raise CheckFailed(f"detail is not a string: {body.get('detail')!r}")
    if point is not None and body.get("point") != point:
        raise CheckFailed(f"expected point={point}, got {body.get('point')!r}")
    return body


def route_payload(start, end, **extra):
    return {
        "start_lat": start[0],
        "start_lon": start[1],
        "end_lat": end[0],
        "end_lon": end[1],
        **extra,
    }


HAMBURG_NORTH = (53.601868354000864, 9.958488011227798)
HAMBURG_CENTRE = (53.540497496406005, 10.00397785391674)
BERLIN = (52.520008, 13.404954)
HAMBURG = (53.551086, 9.993682)
MUNICH = (48.1351, 11.5820)
HELGOLAND = (54.1823, 7.8863)
CUXHAVEN = (53.8608, 8.7046)
PARIS = (48.8566, 2.3522)


def check_fastapi_health():
    body = expect_ok(f"{fastapi_base}/api/health")
    if body.get("status") != "ok" or body.get("graphhopper") != "ok":
        raise CheckFailed(f"unexpected health body: {body}")


def check_web():
    with urllib.request.urlopen(f"{web_base}/", timeout=10) as response:
        html = response.read().decode("utf-8")
    script = re.search(r'<script\b[^>]*\bsrc="(/assets/[^"]+\.js)"', html)
    if 'id="root"' not in html or not script:
        raise CheckFailed("expected the built React page and its entry script")
    with urllib.request.urlopen(f"{web_base}{script.group(1)}", timeout=10) as response:
        if not response.headers.get_content_type().endswith("javascript") or not response.read(1):
            raise CheckFailed("expected a nonempty JavaScript entry script")


def check_countries():
    body = expect_ok(f"{fastapi_base}/api/countries")
    if not any(item.get("country") == "germany" for item in body):
        raise CheckFailed("germany missing")


def check_country():
    body = expect_ok(f"{fastapi_base}/api/country")
    if not body.get("boundary"):
        raise CheckFailed("boundary missing")
    missing = {"country", "city", "centre", "bbox", "polygon", "boundary"} - set(body)
    if missing:
        raise CheckFailed(f"missing keys: {sorted(missing)}")


def check_route(start, end, **extra):
    def run():
        body = expect_ok(f"{fastapi_base}/api/route", route_payload(start, end, **extra))
        if body.get("type") != "Feature":
            raise CheckFailed("expected GeoJSON Feature")
        km = (body.get("properties") or {}).get("total_length_m", 0) / 1000
        return f"{km:.1f} km"

    return run


def check_compare(start, end):
    def run():
        body = expect_ok(f"{fastapi_base}/api/compare", route_payload(start, end))
        labels = [f.get("properties", {}).get("label") for f in body.get("features", [])]
        if labels != ["fastest", "balanced", "safest"]:
            raise CheckFailed(f"expected fastest, balanced and safest routes, got {labels}")
        return ", ".join(labels)

    return run


def check_reverse():
    query = urllib.parse.urlencode({"lat": HAMBURG[0], "lon": HAMBURG[1]})
    body = expect_ok(f"{fastapi_base}/api/reverse?{query}")
    label = body.get("label")
    if not isinstance(label, str) or not label.strip():
        raise CheckFailed(f"missing label: {body}")
    return label


def check_graphhopper_health():
    expect_ok(f"{graphhopper_base}/api/health")


def check_error(payload, status, code, point=None):
    def run():
        body = expect_error(f"{fastapi_base}/api/route", payload, status, code, point)
        return body["detail"]

    return run


checks = [("React page and asset", check_web)] if web_base else [
    ("GraphHopper health", check_graphhopper_health)
]
checks += [
    ("FastAPI health", check_fastapi_health),
    ("Countries", check_countries),
    ("Country boundary", check_country),
    ("Short Germany route", check_route(HAMBURG_NORTH, HAMBURG_CENTRE, x=0.0, y=1.0)),
    ("Berlin -> Hamburg route", check_route(BERLIN, HAMBURG, x=1.0, y=1.0)),
    ("Short compare", check_compare(HAMBURG_NORTH, HAMBURG_CENTRE)),
    ("Berlin -> Munich compare", check_compare(BERLIN, MUNICH)),
    (
        "Error no_route (Helgoland -> Cuxhaven)",
        check_error(route_payload(HELGOLAND, CUXHAVEN, x=1.0, y=1.0), 404, "no_route"),
    ),
    (
        "Error outside_area (Paris)",
        check_error(route_payload(PARIS, HAMBURG, x=1.0, y=1.0), 422, "outside_area", "start"),
    ),
    (
        "Error invalid_input (x/y off the slider line)",
        check_error(route_payload(HAMBURG_NORTH, HAMBURG_CENTRE, x=0.5, y=0.5), 422, "invalid_input"),
    ),
    ("Reverse geocode", check_reverse),
]

failures = 0
for label, check in checks:
    started = time.perf_counter()
    try:
        info = check()
    except CheckFailed as exc:
        failures += 1
        print(f"FAIL - {label} ({(time.perf_counter() - started) * 1000:.0f} ms): {exc}")
        continue
    except Exception as exc:  # connection refused, timeouts, ...
        failures += 1
        print(f"FAIL - {label} ({(time.perf_counter() - started) * 1000:.0f} ms): {exc!r}")
        continue
    elapsed_ms = (time.perf_counter() - started) * 1000
    suffix = f" - {info}" if isinstance(info, str) and info else ""
    print(f"ok   - {label} ({elapsed_ms:.0f} ms){suffix}")

if failures:
    raise SystemExit(f"{failures} of {len(checks)} checks failed")
print(f"all {len(checks)} checks passed")
PY
