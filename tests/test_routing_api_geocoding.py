"""Tests for /api/geocode and /api/reverse (Photon/Nominatim are mocked)."""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import httpx
import pytest
from fastapi.testclient import TestClient

from safe_cycling.api import geocoding, routing_server
from safe_cycling.api.boundary import GermanyBoundary
from safe_cycling.api.geocoding import (
    Geocoder,
    GeocoderConfig,
    Place,
    RateLimiter,
    TTLCache,
    dedupe_places,
    nominatim_label,
    photon_label,
)

HBF_LABEL = "Hamburg Hauptbahnhof (railway station), Hachmannplatz 16, St. Georg, 20099 Hamburg"
BBOX = {"north": 55.0588, "south": 47.2701, "east": 15.0418, "west": 5.8663}


class FakeClock:
    def __init__(self) -> None:
        self.now = 1000.0
        self.sleeps: list[float] = []

    def __call__(self) -> float:
        return self.now

    def sleep(self, seconds: float) -> None:
        self.sleeps.append(seconds)
        self.now += seconds


def photon_feature(lon: float, lat: float, **props: Any) -> dict[str, Any]:
    return {
        "type": "Feature",
        "geometry": {"type": "Point", "coordinates": [lon, lat]},
        "properties": props,
    }


HAUPTBAHNHOF = photon_feature(
    10.0067,
    53.5528,
    name="Hamburg Hauptbahnhof",
    osm_key="railway",
    osm_value="station",
    street="Hachmannplatz",
    housenumber="16",
    postcode="20099",
    city="Hamburg",
    district="St. Georg",
    state="Hamburg",
    type="house",
)


class FakeProviders:
    """Mock transport for Photon (search + reverse) and Nominatim."""

    def __init__(self) -> None:
        self.requests: list[httpx.Request] = []
        self.photon: Callable[[httpx.Request], httpx.Response] = lambda r: httpx.Response(
            200, json={"type": "FeatureCollection", "features": [HAUPTBAHNHOF]}
        )
        self.reverse: Callable[[httpx.Request], httpx.Response] = lambda r: httpx.Response(
            200, json={"type": "FeatureCollection", "features": [HAUPTBAHNHOF]}
        )
        self.nominatim: Callable[[httpx.Request], httpx.Response] = lambda r: httpx.Response(
            200,
            json=[
                {
                    "lat": "48.1402",
                    "lon": "11.5600",
                    "name": "München Hauptbahnhof",
                    "category": "railway",
                    "type": "station",
                    "display_name": "München Hauptbahnhof, Bayerstraße, München, Deutschland",
                    "address": {
                        "road": "Bayerstraße",
                        "house_number": "10a",
                        "suburb": "Maxvorstadt",
                        "city": "München",
                        "state": "Bayern",
                        "postcode": "80335",
                    },
                }
            ],
        )

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        host, path = request.url.host, request.url.path
        if host == "photon.komoot.io" and path == "/api":
            return self.photon(request)
        if host == "photon.komoot.io" and path == "/reverse":
            return self.reverse(request)
        if host == "nominatim.openstreetmap.org" and path == "/search":
            return self.nominatim(request)
        raise AssertionError(f"unexpected upstream request to {host}{path}")

    def hosts(self, host: str) -> list[httpx.Request]:
        return [r for r in self.requests if r.url.host == host]


@pytest.fixture
def clock() -> FakeClock:
    return FakeClock()


@pytest.fixture
def providers(monkeypatch: pytest.MonkeyPatch, clock: FakeClock) -> FakeProviders:
    fake = FakeProviders()
    country = routing_server.CountryData(
        name="germany",
        centre={"lat": 51.16336, "lon": 10.44768},
        bbox=BBOX,
        polygon=[],
        boundary=None,
        area=GermanyBoundary(bbox=BBOX),  # bbox-only area check
    )
    monkeypatch.setattr(routing_server, "_countries", {"germany": country})
    geocoder = Geocoder(
        GeocoderConfig(),
        transport=httpx.MockTransport(fake),
        nominatim_limiter=RateLimiter(1.0, clock=clock, sleep=clock.sleep),
        clock=clock,
    )
    monkeypatch.setattr(routing_server, "_geocoder", geocoder)
    return fake


@pytest.fixture
def client() -> TestClient:
    return TestClient(routing_server.app)


# ---------------------------------------------------------------- forward
def test_photon_gets_bbox_lang_and_bias(client, providers):
    response = client.get("/api/geocode", params={"q": "Hauptbahnhof Hamburg", "limit": 3})
    assert response.status_code == 200
    assert response.json() == [
        {
            "label": HBF_LABEL,
            "lat": 53.5528,
            "lon": 10.0067,
        }
    ]
    (request,) = providers.requests
    params = request.url.params
    assert params["bbox"] == "5.8663,47.2701,15.0418,55.0588"
    assert params["lang"] == "en"
    assert params["q"] == "Hauptbahnhof Hamburg"
    assert (params["lat"], params["lon"]) == ("51.16336", "10.44768")
    assert request.headers["user-agent"] == "SafeCyclingRoutingApp/1.0"


def test_lang_and_bias_parameters(client, providers):
    client.get("/api/geocode", params={"q": "Rathaus", "lang": "de", "lat": 50.73, "lon": 7.1})
    params = providers.requests[0].url.params
    assert params["lang"] == "de"
    assert (params["lat"], params["lon"]) == ("50.73", "7.1")
    response = client.get("/api/geocode", params={"q": "Rathaus", "lang": "xx"})
    assert response.status_code == 422 and response.json()["code"] == "invalid_input"


def test_no_nominatim_while_typing_even_without_results(client, providers):
    providers.photon = lambda r: httpx.Response(200, json={"features": []})
    for fallback in (None, "0", "false"):
        params = {"q": "Nowhereville"} | ({"fallback": fallback} if fallback else {})
        assert client.get("/api/geocode", params=params).json() == []
    assert providers.hosts("nominatim.openstreetmap.org") == []


def test_nominatim_fallback_only_on_explicit_request(client, providers):
    providers.photon = lambda r: httpx.Response(200, json={"features": []})
    response = client.get("/api/geocode", params={"q": "Muenchen Hbf", "fallback": "1"})
    assert response.json() == [
        {
            "label": (
                "München Hauptbahnhof (railway station), "
                "Bayerstraße 10a, Maxvorstadt, 80335 München"
            ),
            "lat": 48.1402,
            "lon": 11.56,
        }
    ]
    (request,) = providers.hosts("nominatim.openstreetmap.org")
    params = request.url.params
    assert params["viewbox"] == "5.8663,55.0588,15.0418,47.2701"
    assert params["bounded"] == "1"
    assert params["countrycodes"] == "de"
    assert params["accept-language"] == "en"
    assert params["format"] == "jsonv2"


def test_fallback_skipped_when_photon_has_results(client, providers):
    client.get("/api/geocode", params={"q": "Hauptbahnhof", "fallback": "1"})
    assert providers.hosts("nominatim.openstreetmap.org") == []


def test_photon_failure_without_fallback_is_upstream_unavailable(client, providers):
    def fail(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("[Errno 8] nodename nor servname provided")

    providers.photon = fail
    response = client.get("/api/geocode", params={"q": "Hauptbahnhof"})
    assert response.status_code == 503
    body = response.json()
    assert body["code"] == "upstream_unavailable"
    assert "Errno" not in body["detail"]
    assert providers.hosts("nominatim.openstreetmap.org") == []

    response = client.get("/api/geocode", params={"q": "Hauptbahnhof", "fallback": "1"})
    assert response.status_code == 200
    assert len(providers.hosts("nominatim.openstreetmap.org")) == 1


def test_both_providers_failing(client, providers):
    providers.photon = lambda r: httpx.Response(500, text="boom")
    providers.nominatim = lambda r: httpx.Response(429, text="slow down")
    response = client.get("/api/geocode", params={"q": "Hauptbahnhof", "fallback": "1"})
    assert response.status_code == 503
    assert response.json()["code"] == "upstream_unavailable"


def test_results_are_cached(client, providers):
    for _ in range(3):
        client.get("/api/geocode", params={"q": "Hauptbahnhof  Hamburg"})
    client.get("/api/geocode", params={"q": "hauptbahnhof hamburg"})
    assert len(providers.hosts("photon.komoot.io")) == 1


def test_cache_entries_expire(providers, clock):
    geocoder = routing_server._geocoder
    assert geocoder is not None
    geocoder.search("Hauptbahnhof", limit=5, bbox=BBOX)
    clock.now += 601
    geocoder.search("Hauptbahnhof", limit=5, bbox=BBOX)
    assert len(providers.hosts("photon.komoot.io")) == 2


def test_nominatim_rate_limit_is_one_per_second(client, providers, clock):
    providers.photon = lambda r: httpx.Response(200, json={"features": []})
    client.get("/api/geocode", params={"q": "first query", "fallback": "1"})
    client.get("/api/geocode", params={"q": "second query", "fallback": "1"})
    client.get("/api/geocode", params={"q": "first query", "fallback": "1"})  # cached
    assert len(providers.hosts("nominatim.openstreetmap.org")) == 2
    assert clock.sleeps == [pytest.approx(1.0)]


def test_nominatim_busy_when_queue_too_long(client, providers, clock, monkeypatch):
    providers.photon = lambda r: httpx.Response(200, json={"features": []})
    limiter = RateLimiter(1.0, clock=clock, sleep=lambda s: None)  # sleeping does not advance time
    monkeypatch.setattr(routing_server._geocoder, "_nominatim_limiter", limiter)
    statuses = [
        client.get("/api/geocode", params={"q": f"query {i}", "fallback": "1"}).status_code
        for i in range(4)
    ]
    assert statuses == [200, 200, 200, 503]
    body = client.get("/api/geocode", params={"q": "query 9", "fallback": "1"}).json()
    assert body["code"] == "busy"


def test_rate_limiter_unit(clock):
    limiter = RateLimiter(1.0, clock=clock, sleep=clock.sleep)
    assert limiter.acquire(max_wait_seconds=2.0)
    assert limiter.acquire(max_wait_seconds=2.0)
    assert clock.sleeps == [1.0]
    blocking = RateLimiter(1.0, clock=clock, sleep=lambda s: None)
    assert blocking.acquire(0.5)
    assert not blocking.acquire(0.5)


def test_shared_limiter_is_process_wide():
    assert geocoding.shared_nominatim_limiter() is geocoding.shared_nominatim_limiter(5.0)
    geocoder = Geocoder(GeocoderConfig())
    try:
        assert geocoder._nominatim_limiter is geocoding.shared_nominatim_limiter()
    finally:
        geocoder.close()


def test_dedupe_and_area_filter(client, providers):
    street = dict(
        name="Hauptstraße",
        osm_key="highway",
        osm_value="residential",
        postcode="53111",
        city="Bonn",
        type="street",
    )
    providers.photon = lambda r: httpx.Response(
        200,
        json={
            "features": [
                HAUPTBAHNHOF,
                photon_feature(10.00671, 53.55281, **HAUPTBAHNHOF["properties"]),  # ~1 m away
                photon_feature(10.0100, 53.5528, **HAUPTBAHNHOF["properties"]),  # ~220 m away
                photon_feature(7.1000, 50.7300, **street),
                photon_feature(7.1030, 50.7310, **street),  # another way of the same street
                photon_feature(2.35, 48.85, name="Paris"),  # outside the area
            ]
        },
    )
    labels = [r["label"] for r in client.get("/api/geocode", params={"q": "x y"}).json()]
    assert labels == [
        HBF_LABEL,
        HBF_LABEL,
        "Hauptstraße, 53111 Bonn",
    ]


def test_dedupe_unit():
    a = Place("A", 50.0, 7.0)
    assert dedupe_places([a, Place("a", 50.00005, 7.00005), Place("A", 50.001, 7.0)]) == [
        a,
        Place("A", 50.001, 7.0),
    ]


@pytest.mark.parametrize(
    ("props", "label"),
    [
        (
            {
                "street": "Mönckebergstraße",
                "housenumber": "7",
                "postcode": "20095",
                "city": "Hamburg",
                "district": "Altstadt",
                "osm_key": "building",
                "osm_value": "yes",
                "type": "house",
            },
            "Mönckebergstraße 7, Altstadt, 20095 Hamburg",
        ),
        (
            {
                "name": "Neustadt an der Weinstraße",
                "osm_key": "place",
                "osm_value": "town",
                "state": "Rheinland-Pfalz",
                "postcode": "67433",
                "type": "city",
                "city": "Neustadt an der Weinstraße",
            },
            "Neustadt an der Weinstraße (town), Rheinland-Pfalz",
        ),
        (
            {
                "name": "Mönckebergstraße",
                "street": "Mönckebergstraße",
                "osm_key": "highway",
                "osm_value": "pedestrian",
                "postcode": "20095",
                "city": "Hamburg",
                "type": "street",
            },
            "Mönckebergstraße, 20095 Hamburg",
        ),
        (
            {
                "name": "Rheinaue",
                "osm_key": "leisure",
                "osm_value": "park",
                "city": "Bonn",
                "state": "Nordrhein-Westfalen",
            },
            "Rheinaue (park), Bonn",
        ),
        ({"name": "Lonely Hut"}, "Lonely Hut"),
        ({}, ""),
    ],
)
def test_photon_labels(props, label):
    assert photon_label(props) == label


def test_nominatim_label_falls_back_to_display_name():
    assert nominatim_label({"display_name": "Somewhere, Deutschland"}) == "Somewhere, Deutschland"


def test_geocode_query_validation(client, providers):
    for params in ({"q": "a"}, {"q": "ab", "limit": 0}, {"q": "ab", "limit": 11}, {}):
        response = client.get("/api/geocode", params=params)
        assert response.status_code == 422
        assert response.json()["code"] == "invalid_input"
        assert isinstance(response.json()["detail"], str)
    assert providers.requests == []


def test_user_agent_from_environment(monkeypatch):
    monkeypatch.setenv("GEOCODER_USER_AGENT", "MyCyclingDeployment/2.0 (ops@example.org)")
    monkeypatch.setenv("NOMINATIM_MIN_INTERVAL_SECONDS", "0.1")
    config = GeocoderConfig.from_environment()
    assert config.user_agent == "MyCyclingDeployment/2.0 (ops@example.org)"
    assert config.nominatim_min_interval_seconds == 1.0  # clamped for the public instance
    monkeypatch.delenv("GEOCODER_USER_AGENT")
    assert GeocoderConfig.from_environment().user_agent == "SafeCyclingRoutingApp/1.0"


def test_ttl_cache_lru_eviction(clock):
    cache: TTLCache[int] = TTLCache(2, 10.0, clock=clock)
    cache.set("a", 1)
    cache.set("b", 2)
    assert cache.get("a") == 1  # refresh "a"
    cache.set("c", 3)
    assert cache.get("b") is None and cache.get("a") == 1 and cache.get("c") == 3
    clock.now += 11
    assert cache.get("a") is None and len(cache) == 1


# ---------------------------------------------------------------- reverse
def test_reverse_returns_label_and_caches(client, providers):
    response = client.get("/api/reverse", params={"lat": 53.5528, "lon": 10.0067})
    assert response.status_code == 200
    assert response.json() == {"label": HBF_LABEL}
    client.get("/api/reverse", params={"lat": 53.552801, "lon": 10.006701})  # same 5-decimal key
    (request,) = providers.requests
    assert request.url.path == "/reverse"
    assert request.url.params["lang"] == "en"
    assert request.url.params["limit"] == "1"


def test_reverse_falls_back_to_coordinates(client, providers):
    def fail(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("slow")

    providers.reverse = fail
    response = client.get("/api/reverse", params={"lat": 53.5528, "lon": 10.0067})
    assert response.json() == {"label": "53.55280, 10.00670"}
    providers.reverse = lambda r: httpx.Response(200, json={"features": []})
    response = client.get("/api/reverse", params={"lat": 53.5528, "lon": 10.0067})
    assert response.json() == {"label": "53.55280, 10.00670"}
    assert len(providers.requests) == 2  # failures are not cached


@pytest.mark.parametrize(
    "params",
    [
        {"lat": 91, "lon": 10},
        {"lat": 50, "lon": -181},
        {"lat": "nan", "lon": 10},
        {"lat": "inf", "lon": 10},
        {"lat": 50},
    ],
)
def test_reverse_validates_coordinates(client, providers, params):
    response = client.get("/api/reverse", params=params)
    assert response.status_code == 422
    assert response.json()["code"] == "invalid_input"
    assert providers.requests == []
