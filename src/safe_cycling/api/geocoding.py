"""Forward/reverse geocoding proxy (Photon first, Nominatim only on request).

Design rules:

* Photon is queried with the Germany ``bbox`` and a consistent ``lang``.
* Nominatim is a fallback that runs **only** when the caller asks for it
  (``fallback=True``; the frontend sets it on an explicit Enter, never while
  typing). Requests to Nominatim are throttled process-wide to at most one per
  second, as required by the public Nominatim usage policy.
* Results of both providers and reverse lookups are kept in a small TTL/LRU
  cache.
* Queries and coordinates are never logged; upstream failures are logged with
  the provider name, exception type and HTTP status only (httpx error messages
  contain the request URL, which includes the query).
"""

from __future__ import annotations

import logging
import math
import os
import threading
import time
from collections import OrderedDict
from collections.abc import Callable, Hashable
from dataclasses import dataclass, replace
from typing import Any, Generic, TypeVar
from urllib.parse import urlparse

import httpx

from safe_cycling.api.env import env_float
from safe_cycling.api.errors import ApiError

logger = logging.getLogger("routing_server.geocoding")

DEFAULT_USER_AGENT = "SafeCyclingRoutingApp/1.0"
DEFAULT_PHOTON_URL = "https://photon.komoot.io"
DEFAULT_NOMINATIM_URL = "https://nominatim.openstreetmap.org"
SUPPORTED_LANGS = ("default", "de", "en", "fr")
LANG_PATTERN = "^(" + "|".join(SUPPORTED_LANGS) + ")$"
PUBLIC_NOMINATIM_HOSTS = frozenset({"nominatim.openstreetmap.org"})

DEDUPE_RADIUS_M = 10.0
# Photon returns every OSM way of a street separately; identical street labels
# (which include postcode and city) this close together are the same street.
STREET_DEDUPE_RADIUS_M = 1000.0

V = TypeVar("V")
Accept = Callable[[float, float], bool]


@dataclass(frozen=True)
class GeocoderConfig:
    photon_url: str = DEFAULT_PHOTON_URL
    nominatim_url: str = DEFAULT_NOMINATIM_URL
    user_agent: str = DEFAULT_USER_AGENT
    lang: str = "en"
    timeout_seconds: float = 5.0
    cache_ttl_seconds: float = 600.0
    cache_size: int = 512
    nominatim_min_interval_seconds: float = 1.0
    nominatim_max_wait_seconds: float = 2.0

    @classmethod
    def from_environment(cls) -> GeocoderConfig:
        lang = os.getenv("GEOCODER_LANG", "en").strip() or "en"
        if lang not in SUPPORTED_LANGS:
            logger.warning("Unsupported GEOCODER_LANG=%r; using 'en'", lang)
            lang = "en"
        config = cls(
            photon_url=os.getenv("PHOTON_BASE_URL", DEFAULT_PHOTON_URL).strip()
            or DEFAULT_PHOTON_URL,
            nominatim_url=os.getenv("NOMINATIM_BASE_URL", DEFAULT_NOMINATIM_URL).strip()
            or DEFAULT_NOMINATIM_URL,
            user_agent=os.getenv("GEOCODER_USER_AGENT", DEFAULT_USER_AGENT).strip()
            or DEFAULT_USER_AGENT,
            lang=lang,
            timeout_seconds=env_float("GEOCODER_TIMEOUT_SECONDS", 5.0, positive=True),
            cache_ttl_seconds=env_float("GEOCODER_CACHE_TTL_SECONDS", 600.0),
            cache_size=int(env_float("GEOCODER_CACHE_SIZE", 512)),
            nominatim_min_interval_seconds=env_float("NOMINATIM_MIN_INTERVAL_SECONDS", 1.0),
        )
        host = urlparse(config.nominatim_url).hostname or ""
        if host in PUBLIC_NOMINATIM_HOSTS and config.nominatim_min_interval_seconds < 1.0:
            logger.warning("Public Nominatim allows at most 1 request/s; clamping interval")
            config = replace(config, nominatim_min_interval_seconds=1.0)
        return config


class TTLCache(Generic[V]):
    """Thread-safe LRU cache whose entries expire after ``ttl_seconds``."""

    def __init__(
        self,
        maxsize: int,
        ttl_seconds: float,
        *,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.maxsize = maxsize
        self.ttl_seconds = ttl_seconds
        self._clock = clock
        self._data: OrderedDict[Hashable, tuple[float, V]] = OrderedDict()
        self._lock = threading.Lock()

    def get(self, key: Hashable) -> V | None:
        with self._lock:
            entry = self._data.get(key)
            if entry is None:
                return None
            expires_at, value = entry
            if expires_at <= self._clock():
                del self._data[key]
                return None
            self._data.move_to_end(key)
            return value

    def set(self, key: Hashable, value: V) -> None:
        if self.maxsize <= 0 or self.ttl_seconds <= 0:
            return
        with self._lock:
            self._data[key] = (self._clock() + self.ttl_seconds, value)
            self._data.move_to_end(key)
            while len(self._data) > self.maxsize:
                self._data.popitem(last=False)

    def clear(self) -> None:
        with self._lock:
            self._data.clear()

    def __len__(self) -> int:
        with self._lock:
            return len(self._data)


class RateLimiter:
    """Process-wide minimum interval between calls (slot reservation)."""

    def __init__(
        self,
        min_interval_seconds: float,
        *,
        clock: Callable[[], float] = time.monotonic,
        sleep: Callable[[float], None] = time.sleep,
    ) -> None:
        self.min_interval_seconds = min_interval_seconds
        self._clock = clock
        self._sleep = sleep
        self._next_slot = float("-inf")
        self._lock = threading.Lock()

    def acquire(self, max_wait_seconds: float) -> bool:
        """Wait for the next free slot; return False if that would exceed max_wait."""
        with self._lock:
            now = self._clock()
            start = max(now, self._next_slot)
            wait = start - now
            if wait > max_wait_seconds:
                return False
            self._next_slot = start + self.min_interval_seconds
        if wait > 0:
            self._sleep(wait)
        return True


_shared_limiter: RateLimiter | None = None
_shared_limiter_lock = threading.Lock()


def shared_nominatim_limiter(min_interval_seconds: float = 1.0) -> RateLimiter:
    """Return the one Nominatim limiter of this process (created on first use)."""
    global _shared_limiter
    with _shared_limiter_lock:
        if _shared_limiter is None:
            _shared_limiter = RateLimiter(min_interval_seconds)
        return _shared_limiter


@dataclass(frozen=True)
class Place:
    label: str
    lat: float
    lon: float
    is_street: bool = False

    def to_dict(self) -> dict[str, Any]:
        return {"label": self.label, "lat": self.lat, "lon": self.lon}


class _UpstreamError(Exception):
    """Internal: a geocoding provider failed (network, HTTP status, bad JSON)."""


class Geocoder:
    def __init__(
        self,
        config: GeocoderConfig | None = None,
        *,
        client: httpx.Client | None = None,
        transport: httpx.BaseTransport | None = None,
        nominatim_limiter: RateLimiter | None = None,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.config = config or GeocoderConfig()
        self._owns_client = client is None
        self._client = client or httpx.Client(
            transport=transport,
            timeout=httpx.Timeout(self.config.timeout_seconds),
            headers={"User-Agent": self.config.user_agent},
            follow_redirects=False,
        )
        self._nominatim_limiter = nominatim_limiter or shared_nominatim_limiter(
            self.config.nominatim_min_interval_seconds
        )
        self._cache: TTLCache[Any] = TTLCache(
            self.config.cache_size, self.config.cache_ttl_seconds, clock=clock
        )

    @classmethod
    def from_environment(cls) -> Geocoder:
        return cls(GeocoderConfig.from_environment())

    def close(self) -> None:
        if self._owns_client:
            self._client.close()

    # ------------------------------------------------------------------ search
    def search(
        self,
        query: str,
        *,
        limit: int,
        bbox: dict[str, float],
        bias: tuple[float, float] | None = None,
        fallback: bool = False,
        lang: str | None = None,
        accept: Accept | None = None,
    ) -> list[dict[str, Any]]:
        query = " ".join(query.split())
        lang = lang or self.config.lang

        photon_failed = False
        try:
            places = self._photon_search(query, limit=limit, bbox=bbox, bias=bias, lang=lang)
        except _UpstreamError:
            photon_failed = True
            places = []
        results = _finalize(places, limit=limit, accept=accept)
        if results or not fallback:
            if photon_failed:
                raise ApiError(
                    "upstream_unavailable",
                    "Address search is temporarily unavailable. Please try again later.",
                )
            return results

        try:
            places = self._nominatim_search(query, limit=limit, bbox=bbox, lang=lang)
        except _UpstreamError as exc:
            raise ApiError(
                "upstream_unavailable",
                "Address search is temporarily unavailable. Please try again later.",
            ) from exc
        return _finalize(places, limit=limit, accept=accept)

    def _photon_search(
        self,
        query: str,
        *,
        limit: int,
        bbox: dict[str, float],
        bias: tuple[float, float] | None,
        lang: str,
    ) -> list[Place]:
        upstream_limit = min(limit + 5, 20)  # headroom for dedupe/area filtering
        bbox_param = f"{bbox['west']},{bbox['south']},{bbox['east']},{bbox['north']}"
        key = ("photon", query.casefold(), upstream_limit, lang, bbox_param, _round_bias(bias))
        cached = self._cache.get(key)
        if cached is not None:
            return cached

        params: dict[str, Any] = {"q": query, "limit": upstream_limit, "bbox": bbox_param}
        if lang != "default":
            params["lang"] = lang
        if bias is not None:
            params["lat"], params["lon"] = bias
        data = self._get_json("Photon search", _join(self.config.photon_url, "/api"), params)
        places = _parse_photon(data)
        self._cache.set(key, places)
        return places

    def _nominatim_search(
        self,
        query: str,
        *,
        limit: int,
        bbox: dict[str, float],
        lang: str,
    ) -> list[Place]:
        key = ("nominatim", query.casefold(), limit, lang)
        cached = self._cache.get(key)
        if cached is not None:
            return cached

        if not self._nominatim_limiter.acquire(self.config.nominatim_max_wait_seconds):
            raise ApiError(
                "busy",
                "Too many address searches right now. Please try again in a moment.",
            )
        params: dict[str, Any] = {
            "q": query,
            "format": "jsonv2",
            "limit": limit,
            "addressdetails": 1,
            "countrycodes": "de",
            "viewbox": f"{bbox['west']},{bbox['north']},{bbox['east']},{bbox['south']}",
            "bounded": 1,
        }
        if lang != "default":
            params["accept-language"] = lang
        data = self._get_json(
            "Nominatim search", _join(self.config.nominatim_url, "/search"), params
        )
        places = _parse_nominatim(data)
        self._cache.set(key, places)
        return places

    # ----------------------------------------------------------------- reverse
    def reverse(self, lat: float, lon: float, *, lang: str | None = None) -> str:
        lang = lang or self.config.lang
        key = ("reverse", round(lat, 5), round(lon, 5), lang)
        cached = self._cache.get(key)
        if cached is not None:
            return cached

        params: dict[str, Any] = {"lat": lat, "lon": lon, "limit": 1}
        if lang != "default":
            params["lang"] = lang
        try:
            data = self._get_json(
                "Photon reverse", _join(self.config.photon_url, "/reverse"), params
            )
        except _UpstreamError:
            return coordinate_label(lat, lon)  # not cached: try again next time

        places = _parse_photon(data)
        label = places[0].label if places else coordinate_label(lat, lon)
        self._cache.set(key, label)
        return label

    # ----------------------------------------------------------------- helpers
    def _get_json(self, provider: str, url: str, params: dict[str, Any]) -> Any:
        try:
            response = self._client.get(url, params=params)
        except httpx.HTTPError as exc:
            logger.warning("%s failed: %s", provider, type(exc).__name__)
            raise _UpstreamError(provider) from exc
        if response.status_code >= 400:
            logger.warning("%s failed: HTTP %d", provider, response.status_code)
            raise _UpstreamError(provider)
        try:
            return response.json()
        except ValueError as exc:
            logger.warning("%s returned invalid JSON", provider)
            raise _UpstreamError(provider) from exc


# ---------------------------------------------------------------------- labels
_HINT_OVERRIDES: dict[tuple[str, str], str] = {
    ("railway", "station"): "railway station",
    ("railway", "halt"): "railway stop",
    ("railway", "tram_stop"): "tram stop",
    ("public_transport", "station"): "station",
    ("public_transport", "stop_position"): "stop",
    ("public_transport", "platform"): "stop",
    ("highway", "bus_stop"): "bus stop",
    ("amenity", "bicycle_rental"): "bike rental",
    ("amenity", "bicycle_parking"): "bike parking",
    ("amenity", "bicycle_repair_station"): "bike repair station",
    ("shop", "bicycle"): "bike shop",
    ("aeroway", "aerodrome"): "airport",
}
# Keys whose values are not helpful to users (street classes, building=yes, ...).
_NO_HINT_KEYS = frozenset({"highway", "building", "boundary", "landuse", "addr"})
_NO_HINT_VALUES = frozenset({"yes", "unclassified", "administrative", "house", "residential"})
_PLACE_TYPES = frozenset({"city", "district", "locality", "county", "state"})


def type_hint(osm_key: Any, osm_value: Any) -> str | None:
    if not isinstance(osm_key, str) or not isinstance(osm_value, str):
        return None
    override = _HINT_OVERRIDES.get((osm_key, osm_value))
    if override:
        return override
    if osm_key in _NO_HINT_KEYS or osm_value in _NO_HINT_VALUES:
        return None
    return osm_value.replace("_", " ")


def compose_label(
    *,
    name: str | None,
    street: str | None,
    housenumber: str | None,
    postcode: str | None,
    city: str | None,
    district: str | None,
    state: str | None,
    hint: str | None,
    is_place: bool,
) -> str:
    """Build e.g. ``Hauptbahnhof (railway station), Hachmannplatz 16, St. Georg, 20099 Hamburg``."""
    street_line = f"{street} {housenumber}" if street and housenumber else street
    parts: list[str] = []
    if name:
        parts.append(f"{name} ({hint})" if hint else name)
        if street_line and street_line.casefold() != name.casefold():
            parts.append(street_line)
    elif street_line:
        parts.append(street_line)

    used = {p.casefold() for p in (name, city) if p}
    if district and district.casefold() not in used:
        parts.append(district)
    if city and city.casefold() != (name or "").casefold():
        parts.append(f"{postcode} {city}" if postcode else city)
    elif postcode and not city:
        parts.append(postcode)
    if state and (is_place or not city) and state.casefold() not in used:
        parts.append(state)

    seen: set[str] = set()
    unique = []
    for part in parts:
        if part.casefold() not in seen:
            seen.add(part.casefold())
            unique.append(part)
    return ", ".join(unique)


def coordinate_label(lat: float, lon: float) -> str:
    return f"{lat:.5f}, {lon:.5f}"


def photon_label(props: dict[str, Any]) -> str:
    name = _text(props.get("name"))
    osm_key = props.get("osm_key")
    return compose_label(
        name=name,
        street=_text(props.get("street")),
        housenumber=_text(props.get("housenumber")),
        postcode=_text(props.get("postcode")),
        city=_text(props.get("city")) or _text(props.get("town")) or _text(props.get("village")),
        district=_text(props.get("district")) or _text(props.get("locality")),
        state=_text(props.get("state")),
        hint=type_hint(osm_key, props.get("osm_value")) if name else None,
        is_place=osm_key == "place" or props.get("type") in _PLACE_TYPES,
    )


def nominatim_label(item: dict[str, Any]) -> str:
    address = item.get("address") if isinstance(item.get("address"), dict) else {}
    name = _text(item.get("name"))
    category = item.get("category") or item.get("class")
    label = compose_label(
        name=name,
        street=_first(address, "road", "pedestrian", "cycleway", "footway", "path"),
        housenumber=_text(address.get("house_number")),
        postcode=_text(address.get("postcode")),
        city=_first(address, "city", "town", "village", "municipality"),
        district=_first(address, "suburb", "city_district", "borough", "quarter"),
        state=_text(address.get("state")),
        hint=type_hint(category, item.get("type")) if name else None,
        is_place=category in {"place", "boundary"},
    )
    return label or _text(item.get("display_name")) or ""


def _parse_photon(data: Any) -> list[Place]:
    places: list[Place] = []
    features = data.get("features", []) if isinstance(data, dict) else []
    for feature in features:
        if not isinstance(feature, dict):
            continue
        props = feature.get("properties") or {}
        coords = (feature.get("geometry") or {}).get("coordinates") or []
        point = _lat_lon(coords[1] if len(coords) > 1 else None, coords[0] if coords else None)
        if point is None:
            continue
        lat, lon = point
        label = photon_label(props) or coordinate_label(lat, lon)
        is_street = props.get("type") == "street" or (
            props.get("osm_key") == "highway" and not props.get("housenumber")
        )
        places.append(Place(label, lat, lon, is_street))
    return places


def _parse_nominatim(data: Any) -> list[Place]:
    places: list[Place] = []
    for item in data if isinstance(data, list) else []:
        if not isinstance(item, dict):
            continue
        point = _lat_lon(item.get("lat"), item.get("lon"))
        if point is None:
            continue
        lat, lon = point
        label = nominatim_label(item) or coordinate_label(lat, lon)
        is_street = (item.get("category") or item.get("class")) == "highway"
        places.append(Place(label, lat, lon, is_street))
    return places


def dedupe_places(places: list[Place]) -> list[Place]:
    """Drop results with the same label located (almost) at the same place."""
    kept: list[Place] = []
    for place in places:
        if not any(_same_place(other, place) for other in kept):
            kept.append(place)
    return kept


def _same_place(a: Place, b: Place) -> bool:
    if a.label.casefold() != b.label.casefold():
        return False
    radius = STREET_DEDUPE_RADIUS_M if a.is_street and b.is_street else DEDUPE_RADIUS_M
    return distance_m(a.lat, a.lon, b.lat, b.lon) <= radius


def distance_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Equirectangular distance; accurate to well under 1% at these scales."""
    mean_lat = math.radians((lat1 + lat2) / 2.0)
    dx = math.radians(lon2 - lon1) * math.cos(mean_lat)
    dy = math.radians(lat2 - lat1)
    return 6_371_000.0 * math.hypot(dx, dy)


def _finalize(places: list[Place], *, limit: int, accept: Accept | None) -> list[dict[str, Any]]:
    if accept is not None:
        places = [p for p in places if accept(p.lat, p.lon)]
    return [p.to_dict() for p in dedupe_places(places)[:limit]]


def _lat_lon(lat: Any, lon: Any) -> tuple[float, float] | None:
    try:
        lat_f, lon_f = float(lat), float(lon)
    except (TypeError, ValueError):
        return None
    if not (math.isfinite(lat_f) and math.isfinite(lon_f)):
        return None
    if not (-90.0 <= lat_f <= 90.0 and -180.0 <= lon_f <= 180.0):
        return None
    return lat_f, lon_f


def _text(value: Any) -> str | None:
    if value is None:
        return None
    text = str(value).strip()
    return text or None


def _first(mapping: dict[str, Any], *keys: str) -> str | None:
    for key in keys:
        value = _text(mapping.get(key))
        if value:
            return value
    return None


def _round_bias(bias: tuple[float, float] | None) -> tuple[float, float] | None:
    return None if bias is None else (round(bias[0], 2), round(bias[1], 2))


def _join(base_url: str, path: str) -> str:
    return f"{base_url.rstrip('/')}/{path.lstrip('/')}"
