"""HTTP-level tests for the FastAPI routing adapter (no real network access).

GraphHopper is replaced by an ``httpx.MockTransport``; the real Germany
boundary from ``data/boundaries`` is used for area validation.
"""

from __future__ import annotations

import gzip
import json
import logging
from collections.abc import Callable, Iterator
from typing import Any

import httpx
import pytest
from fastapi.testclient import TestClient

from safe_cycling.api import routing_server
from safe_cycling.api.boundary import load_germany_boundary
from safe_cycling.api.graphhopper_client import (
    GraphHopperClientConfig,
    GraphHopperRoutingClient,
)

HAMBURG_A = {"start_lat": 53.6019, "start_lon": 9.9585, "end_lat": 53.5405, "end_lon": 10.0040}
PARIS = (48.8566, 2.3522)
NORTH_SEA = (54.5, 7.0)
HELGOLAND = (54.1823, 7.8863)
CUXHAVEN = (53.8608, 8.7046)
UPSTREAM_SECRET = "SECRET-UPSTREAM-TEXT at 54.18,7.88"

Handler = Callable[[httpx.Request], httpx.Response]


def _feature(x: float | None = None, y: float | None = None, label: str | None = None) -> dict:
    props: dict[str, Any] = {"total_length_m": 1234.5, "x": x, "y": y, "source": "graphhopper"}
    if label:
        props["label"] = label
    return {
        "type": "Feature",
        "geometry": {"type": "LineString", "coordinates": [[9.95, 53.6], [10.0, 53.54]]},
        "properties": props,
    }


class FakeGraphHopper:
    """Records requests and answers with a configurable handler."""

    def __init__(self, handler: Handler | None = None) -> None:
        self.requests: list[httpx.Request] = []
        self.handler = handler or self.default_handler

    @staticmethod
    def default_handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/health":
            return httpx.Response(200, json={"status": "ok"})
        body = json.loads(request.content)
        if request.url.path == "/api/compare":
            return httpx.Response(
                200,
                json={
                    "type": "FeatureCollection",
                    "features": [
                        _feature(1.0, 0.0, "fastest"),
                        _feature(1.0, 1.0, "balanced"),
                        _feature(0.0, 1.0, "safest"),
                    ],
                },
            )
        return httpx.Response(200, json=_feature(body.get("x"), body.get("y")))

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        return self.handler(request)

    @property
    def paths(self) -> list[str]:
        return [r.url.path for r in self.requests]

    def body(self, index: int = -1) -> dict[str, Any]:
        return json.loads(self.requests[index].content)


@pytest.fixture(scope="module")
def germany_country() -> routing_server.CountryData:
    routing_server._countries.clear()
    routing_server._load_country_metadata()
    return routing_server._countries["germany"]


@pytest.fixture(autouse=True)
def _isolate(monkeypatch: pytest.MonkeyPatch, germany_country) -> Iterator[None]:
    for name in (
        "GRAPHHOPPER_BASE_URL",
        "GRAPHHOPPER_TIMEOUT_SECONDS",
        "GRAPHHOPPER_ROUTE_TIMEOUT_SECONDS",
        "GRAPHHOPPER_COMPARE_TIMEOUT_SECONDS",
        "GRAPHHOPPER_HEALTH_TIMEOUT_SECONDS",
        "CORS_ALLOW_ORIGINS",
        "FASTAPI_ACCESS_LOG",
        "GERMANY_BOUNDARY_GEOJSON",
    ):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setattr(routing_server, "_countries", {"germany": germany_country})
    monkeypatch.setattr(routing_server, "_graphhopper_client", None)
    monkeypatch.setattr(routing_server, "_geocoder", None)
    yield


@pytest.fixture
def gh() -> FakeGraphHopper:
    fake = FakeGraphHopper()
    routing_server._graphhopper_client = GraphHopperRoutingClient(
        GraphHopperClientConfig(base_url="http://gh.test"),
        transport=httpx.MockTransport(fake),
    )
    return fake


@pytest.fixture
def client() -> TestClient:
    return TestClient(routing_server.app)


def _route(**overrides: Any) -> dict[str, Any]:
    return {**HAMBURG_A, "x": 1.0, "y": 1.0, **overrides}


def _assert_error(response: httpx.Response, status: int, code: str) -> dict[str, Any]:
    assert response.status_code == status, response.text
    body = response.json()
    assert body["code"] == code
    assert isinstance(body["detail"], str) and body["detail"]
    return body


# ----------------------------------------------------------------- validation
@pytest.mark.parametrize(
    ("field", "value", "point"),
    [
        ("start_lat", 90.5, "start"),
        ("start_lat", -91.0, "start"),
        ("start_lon", 180.01, "start"),
        ("end_lon", -181.0, "end"),
        ("end_lat", "north", "end"),
    ],
)
def test_route_rejects_out_of_range_coordinates(client, gh, field, value, point):
    body = _assert_error(
        client.post("/api/route", json=_route(**{field: value})), 422, "invalid_input"
    )
    assert body["detail"].startswith("Invalid request: ")
    assert field in body["detail"]
    assert body["point"] == point
    assert body["errors"][0]["loc"] == ["body", field]
    assert gh.requests == []


@pytest.mark.parametrize(
    "raw",
    [
        '{"start_lat": 53.6, "start_lon": 9.95, "end_lat": 53.54, "end_lon": 10, "x": Infinity}',
        '{"start_lat": 53.6, "start_lon": 9.95, "end_lat": 53.54, "end_lon": 10, "y": NaN}',
        '{"start_lat": Infinity, "start_lon": 9.95, "end_lat": 53.54, "end_lon": 10.0}',
        '{"start_lat": 53.6, "start_lon": -Infinity, "end_lat": 53.54, "end_lon": 10.0}',
    ],
)
def test_route_rejects_non_finite_numbers(client, gh, raw):
    response = client.post("/api/route", content=raw, headers={"Content-Type": "application/json"})
    _assert_error(response, 422, "invalid_input")
    assert gh.requests == []


@pytest.mark.parametrize(
    ("x", "y"), [(0.5, 0.5), (0.0, 0.0), (0.999, 0.2), (1.2, 1.0), (1.0, -0.1)]
)
def test_route_rejects_coefficients_off_the_slider_line(client, gh, x, y):
    body = _assert_error(client.post("/api/route", json=_route(x=x, y=y)), 422, "invalid_input")
    assert "point" not in body
    assert gh.requests == []


@pytest.mark.parametrize(
    ("x", "y", "sent"),
    [
        (1.0, 0.0, (1.0, 0.0)),
        (1.0, 0.37, (1.0, 0.37)),
        (0.2, 1.0, (0.2, 1.0)),
        (0.0, 1.0, (0.0, 1.0)),
        (1.0 - 1e-12, 0.5, (1.0, 0.5)),
        (0.25, 1.0 - 5e-10, (0.25, 1.0)),
    ],
)
def test_route_accepts_and_snaps_slider_coefficients(client, gh, x, y, sent):
    response = client.post("/api/route", json=_route(x=x, y=y))
    assert response.status_code == 200, response.text
    body = gh.body()
    assert (body["x"], body["y"]) == sent
    assert body["country"] == "germany"
    assert "city" not in body


def test_route_defaults_to_balanced(client, gh):
    assert client.post("/api/route", json=HAMBURG_A).status_code == 200
    assert (gh.body()["x"], gh.body()["y"]) == (1.0, 1.0)


@pytest.mark.parametrize(
    ("overrides", "point"),
    [
        ({"start_lat": PARIS[0], "start_lon": PARIS[1]}, "start"),
        ({"end_lat": NORTH_SEA[0], "end_lon": NORTH_SEA[1]}, "end"),
        ({"end_lat": 47.6, "end_lon": 9.4}, "end"),  # middle of Lake Constance
    ],
)
@pytest.mark.parametrize("path", ["/api/route", "/api/compare"])
def test_points_outside_germany_are_rejected(client, gh, overrides, point, path):
    body = _assert_error(client.post(path, json=_route(**overrides)), 422, "outside_area")
    assert body["point"] == point
    assert gh.requests == []


def test_island_and_border_points_are_inside(client, gh):
    payload = _route(
        start_lat=HELGOLAND[0], start_lon=HELGOLAND[1], end_lat=CUXHAVEN[0], end_lon=CUXHAVEN[1]
    )
    assert client.post("/api/route", json=payload).status_code == 200


def test_non_germany_country_is_invalid(client, gh):
    body = _assert_error(
        client.post("/api/route", json=_route(country="france")), 422, "invalid_input"
    )
    assert "country" in body["detail"]
    assert (
        client.post("/api/route", json=_route(country="Germany", city="hamburg")).status_code == 200
    )


@pytest.mark.parametrize(
    "content",
    ["", "{not json", "[]", '{"start_lat": 53.6}'],
)
def test_malformed_bodies_get_string_detail(client, gh, content):
    response = client.post(
        "/api/route", content=content, headers={"Content-Type": "application/json"}
    )
    body = _assert_error(response, 422, "invalid_input")
    assert body["detail"].startswith("Invalid request: ")
    assert isinstance(body["errors"], list)


# --------------------------------------------------------------- error mapping
@pytest.mark.parametrize(
    ("gh_status", "gh_body", "status", "code", "point"),
    [
        (400, {"code": "invalid_input"}, 422, "invalid_input", None),
        (422, {"code": "point_not_found", "point": "end"}, 422, "point_not_found", "end"),
        (422, {"code": "point_not_found", "point": "start"}, 422, "point_not_found", "start"),
        (422, {"code": "route_too_long"}, 422, "route_too_long", None),
        (404, {"code": "no_route"}, 404, "no_route", None),
        (504, {"code": "timeout"}, 504, "timeout", None),
        (503, {"code": "busy"}, 503, "busy", None),
        (500, {"code": "internal_error"}, 500, "internal_error", None),
    ],
)
@pytest.mark.parametrize("path", ["/api/route", "/api/compare"])
def test_graphhopper_error_codes_pass_through(
    client, gh, gh_status, gh_body, status, code, point, path
):
    gh.handler = lambda request: httpx.Response(
        gh_status, json={"message": UPSTREAM_SECRET, **gh_body}
    )
    body = _assert_error(client.post(path, json=_route()), status, code)
    assert body.get("point") == point
    assert "SECRET" not in body["detail"]
    assert len(gh.requests) == 1


@pytest.mark.parametrize(
    ("gh_status", "gh_body", "status", "code", "point"),
    [
        (
            404,
            {"error": "[ConnectionNotFoundException: Connection between locations not found]"},
            404,
            "no_route",
            None,
        ),
        (
            404,
            {"error": "[PointNotFoundException: Cannot find point 0: 54.18,7.88]"},
            422,
            "point_not_found",
            "start",
        ),
        (
            404,
            {"error": "[PointNotFoundException: Cannot find point 1: 54.18,7.88]"},
            422,
            "point_not_found",
            "end",
        ),
        (404, {"code": 404, "message": "HTTP 404 Not Found"}, 404, "no_route", None),
        (404, "Not Found", 404, "no_route", None),
        (400, {"error": "java.lang.NullPointerException"}, 422, "invalid_input", None),
        (405, {"error": "method_not_allowed"}, 422, "invalid_input", None),
        (429, {}, 503, "busy", None),
        (503, {}, 503, "busy", None),
        (504, "<html>Gateway Timeout</html>", 504, "timeout", None),
        (502, "<html>Bad Gateway</html>", 503, "upstream_unavailable", None),
        (
            500,
            "java.lang.IllegalStateException\n\tat org.Foo(Foo.java:1)",
            500,
            "internal_error",
            None,
        ),
        (418, {"code": "some_future_code", "message": "x"}, 422, "invalid_input", None),
    ],
)
def test_legacy_and_unknown_error_shapes(client, gh, gh_status, gh_body, status, code, point):
    if isinstance(gh_body, str):
        gh.handler = lambda request: httpx.Response(gh_status, text=gh_body)
    else:
        gh.handler = lambda request: httpx.Response(gh_status, json=gh_body)
    body = _assert_error(client.post("/api/route", json=_route()), status, code)
    assert body.get("point") == point
    for leaked in ("Exception", "java.", "html", "54.18"):
        assert leaked not in body["detail"]


@pytest.mark.parametrize(
    ("exc", "status", "code"),
    [
        (httpx.ConnectError("[Errno 111] Connection refused"), 503, "upstream_unavailable"),
        (
            httpx.RemoteProtocolError("Server disconnected without sending a response."),
            503,
            "upstream_unavailable",
        ),
        (httpx.ReadTimeout("timed out"), 504, "timeout"),
        (httpx.ConnectTimeout("timed out"), 503, "upstream_unavailable"),
        (httpx.WriteTimeout("timed out"), 504, "timeout"),
        (httpx.PoolTimeout("pool exhausted"), 503, "busy"),
    ],
)
@pytest.mark.parametrize("path", ["/api/route", "/api/compare"])
def test_transport_errors_are_mapped(client, gh, exc, status, code, path):
    def raise_exc(request: httpx.Request) -> httpx.Response:
        raise exc

    gh.handler = raise_exc
    body = _assert_error(client.post(path, json=_route()), status, code)
    assert "Errno" not in body["detail"]
    assert "Server disconnected" not in body["detail"]


def test_missing_graphhopper_configuration_is_upstream_unavailable(client):
    _assert_error(client.post("/api/route", json=_route()), 503, "upstream_unavailable")


def test_invalid_json_from_graphhopper_is_internal_error(client, gh):
    gh.handler = lambda request: httpx.Response(200, text="<html>oops</html>")
    body = _assert_error(client.post("/api/route", json=_route()), 500, "internal_error")
    assert "html" not in body["detail"]


def test_unsupported_success_shape_is_internal_error(client, gh):
    gh.handler = lambda request: httpx.Response(200, json={"hello": "world"})
    _assert_error(client.post("/api/route", json=_route()), 500, "internal_error")


def test_builtin_graphhopper_response_is_normalized(client, gh):
    gh.handler = lambda request: httpx.Response(
        200,
        json={
            "paths": [
                {
                    "distance": 1000.0,
                    "time": 240000,
                    "points": {"type": "LineString", "coordinates": [[9.9, 53.5], [10.0, 53.6]]},
                }
            ]
        },
    )
    body = client.post("/api/route", json=_route(x=1.0, y=0.0)).json()
    assert body["type"] == "Feature"
    assert body["properties"]["total_length_m"] == 1000.0
    assert body["properties"]["estimated_time_min"] == 4


def test_unexpected_exception_returns_generic_json(gh, monkeypatch):
    def explode(_req):
        raise RuntimeError("database password is hunter2")

    monkeypatch.setattr(routing_server, "_check_points_in_area", explode)
    response = TestClient(routing_server.app, raise_server_exceptions=False).post(
        "/api/route", json=_route()
    )
    _assert_error(response, 500, "internal_error")
    assert "hunter2" not in response.text


def test_unknown_path_has_string_detail_and_code(client):
    body = _assert_error(client.get("/api/does-not-exist"), 404, "not_found")
    assert body["detail"] == "Not Found"


# ---------------------------------------------------------------------- compare
def test_compare_returns_three_presets_with_single_upstream_call(client, gh):
    response = client.post("/api/compare", json=HAMBURG_A)
    assert response.status_code == 200
    labels = [f["properties"]["label"] for f in response.json()["features"]]
    assert labels == ["fastest", "balanced", "safest"]
    assert gh.paths == ["/api/compare"]
    assert "x" not in gh.body() and "y" not in gh.body()


@pytest.mark.parametrize("gh_status", [400, 404, 500, 503])
def test_compare_has_no_per_preset_fallback(client, gh, gh_status):
    gh.handler = lambda request: httpx.Response(gh_status, json={"error": "nope"})
    response = client.post("/api/compare", json=HAMBURG_A)
    assert response.status_code >= 400
    assert gh.paths == ["/api/compare"]


# ------------------------------------------------------------ client & timeouts
def test_route_and_compare_use_their_own_timeouts(client, gh):
    client.post("/api/route", json=_route())
    client.post("/api/compare", json=HAMBURG_A)
    route_timeout, compare_timeout = (r.extensions["timeout"] for r in gh.requests)
    assert route_timeout["read"] == 60.0
    assert compare_timeout["read"] == 65.0
    assert route_timeout["connect"] == 5.0


def test_timeout_configuration_from_environment(monkeypatch):
    monkeypatch.setenv("GRAPHHOPPER_BASE_URL", "http://gh.test")
    config = GraphHopperClientConfig.from_environment()
    assert (config.route_timeout_seconds, config.compare_timeout_seconds) == (60.0, 65.0)
    assert config.health_timeout_seconds == 2.0

    monkeypatch.setenv("GRAPHHOPPER_TIMEOUT_SECONDS", "12")
    config = GraphHopperClientConfig.from_environment()
    assert (config.route_timeout_seconds, config.compare_timeout_seconds) == (12.0, 17.0)
    assert config.timeout_seconds == 12.0

    monkeypatch.setenv("GRAPHHOPPER_ROUTE_TIMEOUT_SECONDS", "20")
    monkeypatch.setenv("GRAPHHOPPER_COMPARE_TIMEOUT_SECONDS", "40")
    monkeypatch.setenv("GRAPHHOPPER_HEALTH_TIMEOUT_SECONDS", "1.5")
    config = GraphHopperClientConfig.from_environment()
    assert (config.route_timeout_seconds, config.compare_timeout_seconds) == (20.0, 40.0)
    assert config.health_timeout_seconds == 1.5


def test_one_shared_http_client_is_reused(client, gh, monkeypatch):
    shared = routing_server._graphhopper_client
    created: list[object] = []
    real_client = httpx.Client

    def counting_client(*args: Any, **kwargs: Any) -> httpx.Client:
        created.append(object())
        return real_client(*args, **kwargs)

    monkeypatch.setattr(httpx, "Client", counting_client)
    for _ in range(3):
        assert client.post("/api/route", json=_route()).status_code == 200
    assert created == []
    assert routing_server._graphhopper_client is shared
    assert not shared._client.is_closed


def test_lifespan_creates_and_closes_shared_clients(monkeypatch):
    monkeypatch.setenv("GRAPHHOPPER_BASE_URL", "http://gh.test")
    with TestClient(routing_server.app):
        gh_client = routing_server._graphhopper_client
        geocoder = routing_server._geocoder
        assert gh_client is not None and geocoder is not None
        assert not gh_client._client.is_closed
    assert routing_server._graphhopper_client is None
    assert routing_server._geocoder is None
    assert gh_client._client.is_closed
    assert geocoder._client.is_closed


# ----------------------------------------------------------------------- health
def test_health_ok_when_graphhopper_answers(client, gh):
    response = client.get("/api/health")
    assert response.status_code == 200
    body = response.json()
    assert body["status"] == "ok" and body["graphhopper"] == "ok"
    assert body["countries"] == ["germany"]
    assert body["graphhopper_configured"] is True
    assert gh.paths == ["/api/health"]
    assert gh.requests[0].extensions["timeout"]["read"] == 2.0


@pytest.mark.parametrize("failure", ["status", "connect", "timeout"])
def test_health_degraded_when_graphhopper_fails(client, gh, failure):
    def handler(request: httpx.Request) -> httpx.Response:
        if failure == "connect":
            raise httpx.ConnectError("[Errno 61] Connection refused")
        if failure == "timeout":
            raise httpx.ReadTimeout("slow")
        return httpx.Response(500, text="boom")

    gh.handler = handler
    response = client.get("/api/health")
    assert response.status_code == 503
    assert response.json()["status"] == "degraded"
    assert response.json()["graphhopper"] == "unreachable"


def test_health_degraded_when_not_configured(client):
    response = client.get("/api/health")
    assert response.status_code == 503
    assert response.json()["graphhopper_configured"] is False


# ---------------------------------------------------------------- country data
def test_country_payload_keeps_keys_and_shrinks(client, germany_country):
    response = client.get("/api/country", headers={"Accept-Encoding": "identity"})
    assert response.status_code == 200
    assert response.headers.get("content-encoding") is None
    body = response.json()
    assert set(body) == {"country", "city", "centre", "bbox", "polygon", "boundary"}
    assert body["country"] == "germany" and body["polygon"] == []
    assert body["centre"] == {"lat": 51.16336, "lon": 10.44768}
    assert body["bbox"] == {"north": 55.0588, "south": 47.2701, "east": 15.0418, "west": 5.8663}

    boundary = body["boundary"]
    assert boundary["type"] == "FeatureCollection"
    assert len(boundary["features"]) == 1
    geometry = boundary["features"][0]["geometry"]
    assert geometry["type"] == "MultiPolygon"

    stats = germany_country.area.stats
    assert stats["raw_features"] == 11 and stats["land_features"] == 2
    assert stats["display_vertices"] < stats["full_vertices"] / 5
    assert len(response.content) < stats["raw_bytes"] / 8  # 2.17 MB -> ~175 kB

    coords = [c for polygon in geometry["coordinates"] for ring in polygon for c in ring]
    assert all(round(v, 5) == v for c in coords[:2000] for v in c)


def test_country_payload_is_served_gzipped(client, germany_country):
    response = client.get("/api/country", headers={"Accept-Encoding": "gzip"})
    assert response.headers["content-encoding"] == "gzip"
    assert "accept-encoding" in response.headers["vary"].lower()
    # httpx transparently decodes; compare against the cached raw payload
    assert response.content == germany_country.payload_json
    assert len(germany_country.payload_gzip) < 100_000
    assert gzip.decompress(germany_country.payload_gzip) == germany_country.payload_json


def test_city_alias_and_unknown_country(client):
    assert client.get("/api/city", params={"city": "hamburg"}).json()["country"] == "germany"
    body = _assert_error(client.get("/api/country", params={"country": "france"}), 404, "not_found")
    assert "france" in body["detail"]


def test_boundary_loader_keeps_land_and_repairs_geometry(tmp_path):
    bow_tie = [[[5.0, 47.0], [15.0, 55.0], [15.0, 47.0], [5.0, 55.0], [5.0, 47.0]]]
    land = [[[6.0, 48.0], [14.0, 48.0], [14.0, 54.0], [6.0, 54.0], [6.0, 48.0]]]
    water = [[[6.0, 54.0], [14.0, 54.0], [14.0, 55.5], [6.0, 55.5], [6.0, 54.0]]]
    path = tmp_path / "boundary.geojson"
    path.write_text(
        json.dumps(
            {
                "type": "FeatureCollection",
                "features": [
                    {
                        "type": "Feature",
                        "properties": {"gf": 4},
                        "geometry": {"type": "Polygon", "coordinates": land},
                    },
                    {
                        "type": "Feature",
                        "properties": {"gf": 1},
                        "geometry": {"type": "Polygon", "coordinates": water},
                    },
                    {
                        "type": "Feature",
                        "properties": {"gf": 3},
                        "geometry": {"type": "Polygon", "coordinates": bow_tie},
                    },
                ],
            }
        )
    )
    area = load_germany_boundary(path, fallback_bbox=routing_server._germany_bbox)
    assert area.land is not None and area.land.is_valid
    assert area.stats["land_features"] == 2
    assert area.contains(51.0, 10.0)
    assert not area.contains(55.3, 10.0)  # water only
    assert area.bbox["north"] == 55.0


def test_boundary_loader_falls_back_to_bbox(tmp_path):
    area = load_germany_boundary(
        tmp_path / "missing.geojson", fallback_bbox=routing_server._germany_bbox
    )
    assert area.land is None and area.display_geojson is None
    assert area.contains(51.0, 10.0)
    assert not area.contains(*PARIS)


# --------------------------------------------------------------- CORS & gzip
def test_cors_default_allowlist(client):
    allowed = client.get("/api/countries", headers={"Origin": "http://localhost:5173"})
    assert allowed.headers["access-control-allow-origin"] == "http://localhost:5173"
    denied = client.get("/api/countries", headers={"Origin": "https://evil.example"})
    assert "access-control-allow-origin" not in denied.headers
    preflight = client.options(
        "/api/route",
        headers={"Origin": "https://evil.example", "Access-Control-Request-Method": "POST"},
    )
    assert preflight.status_code == 400


def test_cors_allowlist_from_environment(monkeypatch):
    monkeypatch.setenv("CORS_ALLOW_ORIGINS", "https://bike.example.org, https://other.example/")
    test_client = TestClient(routing_server.create_app())
    for origin in ("https://bike.example.org", "https://other.example"):
        response = test_client.get("/api/countries", headers={"Origin": origin})
        assert response.headers["access-control-allow-origin"] == origin
    response = test_client.get("/api/countries", headers={"Origin": "http://localhost:5173"})
    assert "access-control-allow-origin" not in response.headers


def test_large_route_responses_are_gzipped(client, gh):
    big = _feature(1.0, 1.0)
    big["geometry"]["coordinates"] = [[10.0 + i * 1e-4, 53.5] for i in range(500)]
    gh.handler = lambda request: httpx.Response(200, json=big)
    response = client.post("/api/route", json=_route(), headers={"Accept-Encoding": "gzip"})
    assert response.headers["content-encoding"] == "gzip"
    assert len(response.json()["geometry"]["coordinates"]) == 500


# ------------------------------------------------------------- logging/privacy
def test_access_log_filter_strips_query_strings():
    record = logging.LogRecord(
        "uvicorn.access",
        logging.INFO,
        __file__,
        1,
        '%s - "%s %s HTTP/%s" %d',
        ("127.0.0.1:5000", "GET", "/api/geocode?q=Hauptstr+5&limit=5", "1.1", 200),
        None,
    )
    assert routing_server.QueryStringScrubber().filter(record)
    assert record.getMessage() == '127.0.0.1:5000 - "GET /api/geocode HTTP/1.1" 200'


def test_private_logging_configuration(monkeypatch):
    access_logger = logging.getLogger("uvicorn.access")
    httpx_logger = logging.getLogger("httpx")
    monkeypatch.setattr(access_logger, "filters", [])
    monkeypatch.setattr(access_logger, "disabled", False)
    monkeypatch.setattr(httpx_logger, "level", logging.INFO)

    routing_server._configure_private_logging()
    routing_server._configure_private_logging()
    assert (
        sum(isinstance(f, routing_server.QueryStringScrubber) for f in access_logger.filters) == 1
    )
    # httpx logs full upstream URLs (geocode queries, coordinates) at INFO.
    assert httpx_logger.level == logging.WARNING

    monkeypatch.setenv("FASTAPI_ACCESS_LOG", "0")
    routing_server._configure_private_logging()
    assert access_logger.disabled is True
