"""
FastAPI adapter for the Safe Cycling GraphHopper backend.

Production routing is Germany-wide and GraphHopper-only. The Python service
keeps the frontend API stable, owns country metadata/geocoding, validates
requests, and proxies route calculation to the Java GraphHopper service.

Errors are always JSON ``{"detail": str, "code": str, "point"?: "start"|"end"}``
(see ``safe_cycling.api.errors``).

Usage:
    python -m safe_cycling.api.routing_server --graphhopper-url http://127.0.0.1:8989
"""

from __future__ import annotations

import argparse
import logging
import os
import threading
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from dataclasses import dataclass
from pathlib import Path
from typing import Annotated, Any

from fastapi import APIRouter, FastAPI, Query, Request
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.middleware.gzip import GZipMiddleware
from fastapi.responses import JSONResponse, Response
from pydantic import BaseModel, Field, field_validator, model_validator
from starlette.exceptions import HTTPException as StarletteHTTPException

from safe_cycling.api.boundary import (
    DEFAULT_DISPLAY_TOLERANCE_DEG,
    DEFAULT_VALIDATION_TOLERANCE_DEG,
    GermanyBoundary,
    encode_json,
    load_germany_boundary,
)
from safe_cycling.api.env import env_flag, env_float
from safe_cycling.api.errors import ApiError
from safe_cycling.api.geocoding import LANG_PATTERN, Geocoder
from safe_cycling.api.graphhopper_client import (
    GraphHopperRoutingClient,
    GraphHopperRoutingError,
)

logger = logging.getLogger("routing_server")

DEFAULT_CORS_ALLOW_ORIGINS = "http://localhost:5173,http://127.0.0.1:5173"
DEFAULT_HOST = "127.0.0.1"
# x/y must lie on the preset polyline (1,0) -> (1,1) -> (0,1) of the slider.
PRESET_SEGMENT_EPS = 1e-9


@dataclass
class CountryData:
    name: str
    centre: dict[str, float]
    bbox: dict[str, float]
    polygon: list[list[float]]
    boundary: dict[str, Any] | None = None
    area: GermanyBoundary | None = None
    payload_json: bytes = b""
    payload_gzip: bytes = b""


_countries: dict[str, CountryData] = {}
_countries_lock = threading.Lock()
_default_country = "germany"
_graphhopper_client: GraphHopperRoutingClient | None = None
_geocoder: Geocoder | None = None
_clients_lock = threading.Lock()
_repo_root = Path(__file__).resolve().parents[3]
_default_germany_boundary_path = _repo_root / "data" / "boundaries" / "germany_vg250_sta.geojson"
_germany_bbox = {
    "north": 55.10288,
    "south": 47.14144,
    "east": 15.57808,
    "west": 5.56097,
}
_germany_centre = {"lat": 51.16336, "lon": 10.44768}


# --------------------------------------------------------------------- models
Latitude = Annotated[float, Field(ge=-90.0, le=90.0, allow_inf_nan=False)]
Longitude = Annotated[float, Field(ge=-180.0, le=180.0, allow_inf_nan=False)]
Coefficient = Annotated[float, Field(ge=0.0, le=1.0, allow_inf_nan=False)]


class _PointsRequest(BaseModel):
    start_lat: Latitude
    start_lon: Longitude
    end_lat: Latitude
    end_lon: Longitude
    city: str | None = Field(default=None, description="Deprecated; Germany is the only scope")
    country: str | None = Field(default=None, description="Country scope, defaults to Germany")

    @field_validator("country")
    @classmethod
    def _only_germany(cls, value: str | None) -> str | None:
        if value is not None and value.strip() and _normalize_scope(value) != "germany":
            raise ValueError("only 'germany' is supported")
        return value


class RouteRequest(_PointsRequest):
    x: Coefficient = Field(1.0, description="Length coefficient")
    y: Coefficient = Field(1.0, description="Safety coefficient")

    @model_validator(mode="after")
    def _on_preset_segment(self) -> RouteRequest:
        x_is_one = abs(self.x - 1.0) <= PRESET_SEGMENT_EPS
        y_is_one = abs(self.y - 1.0) <= PRESET_SEGMENT_EPS
        if not (x_is_one or y_is_one):
            raise ValueError(
                "x and y must lie on the slider line: x = 1 with 0 <= y <= 1, "
                "or y = 1 with 0 <= x <= 1"
            )
        # Snap float noise so GraphHopper sees exact preset values.
        if x_is_one:
            self.x = 1.0
        if y_is_one:
            self.y = 1.0
        return self


class CompareRequest(_PointsRequest):
    pass


# -------------------------------------------------------------------- helpers
def _normalize_scope(name: str | None) -> str:
    return (name or _default_country).lower().replace(",", "").replace(" ", "_")


def _ensure_country_metadata() -> None:
    if not _countries:
        with _countries_lock:
            if not _countries:
                _load_country_metadata()


def _get_country(name: str | None = None) -> CountryData:
    _ensure_country_metadata()
    key = _normalize_scope(name)
    if key not in _countries:
        available = ", ".join(_countries)
        raise ApiError("not_found", f"Country '{key}' is not available. Available: {available}")
    return _countries[key]


def _country_response(country: CountryData) -> dict[str, Any]:
    return {
        "country": country.name,
        "city": country.name,
        "centre": country.centre,
        "bbox": country.bbox,
        "polygon": country.polygon,
        "boundary": country.boundary,
    }


def _country_summary(country: CountryData) -> dict[str, Any]:
    return {
        "country": country.name,
        "name": country.name,
        "centre": country.centre,
        "bbox": country.bbox,
    }


def _load_country_metadata() -> None:
    """Load the boundary once and pre-serialize the /api/country payload."""
    global _countries, _default_country
    path = Path(os.getenv("GERMANY_BOUNDARY_GEOJSON", str(_default_germany_boundary_path)))
    area = load_germany_boundary(
        path,
        fallback_bbox=_germany_bbox,
        display_tolerance_deg=env_float(
            "BOUNDARY_DISPLAY_TOLERANCE_DEG", DEFAULT_DISPLAY_TOLERANCE_DEG
        ),
        validation_tolerance_deg=env_float(
            "BOUNDARY_VALIDATION_TOLERANCE_DEG", DEFAULT_VALIDATION_TOLERANCE_DEG
        ),
    )
    country = CountryData(
        name="germany",
        centre=_germany_centre.copy(),
        bbox=area.bbox,
        polygon=[],
        boundary=area.display_geojson,
        area=area,
    )
    country.payload_json, country.payload_gzip = encode_json(_country_response(country))
    _countries = {"germany": country}
    _default_country = "germany"
    logger.info(
        "Loaded Germany metadata: /api/country payload %d bytes (%d gzip)",
        len(country.payload_json),
        len(country.payload_gzip),
    )


def _country_payload_response(request: Request, country: CountryData) -> Response:
    """Serve the cached payload, pre-compressed when the client accepts gzip."""
    headers = {"Vary": "Accept-Encoding"}
    if "gzip" in request.headers.get("accept-encoding", "").lower():
        headers["Content-Encoding"] = "gzip"
        return Response(country.payload_gzip, media_type="application/json", headers=headers)
    return Response(country.payload_json, media_type="application/json", headers=headers)


def _check_points_in_area(req: _PointsRequest) -> None:
    area = _get_country(None).area
    if area is None:
        return
    if not area.contains(req.start_lat, req.start_lon):
        raise ApiError("outside_area", point="start")
    if not area.contains(req.end_lat, req.end_lon):
        raise ApiError("outside_area", point="end")


def _route_payload(req: RouteRequest | CompareRequest) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "start_lat": req.start_lat,
        "start_lon": req.start_lon,
        "end_lat": req.end_lat,
        "end_lon": req.end_lon,
        "country": "germany",
    }
    if isinstance(req, RouteRequest):
        payload["x"] = req.x
        payload["y"] = req.y
    return payload


def _optional_graphhopper_client() -> GraphHopperRoutingClient | None:
    """Return the shared client, creating it if GRAPHHOPPER_BASE_URL is set."""
    global _graphhopper_client
    with _clients_lock:
        if _graphhopper_client is None and os.getenv("GRAPHHOPPER_BASE_URL", "").strip():
            _graphhopper_client = GraphHopperRoutingClient.from_environment()
        return _graphhopper_client


def _get_graphhopper_client() -> GraphHopperRoutingClient:
    client = _optional_graphhopper_client()
    if client is None:
        logger.error("GRAPHHOPPER_BASE_URL is not set; cannot route")
        raise GraphHopperRoutingError("upstream_unavailable")
    return client


def _get_geocoder() -> Geocoder:
    global _geocoder
    with _clients_lock:
        if _geocoder is None:
            _geocoder = Geocoder.from_environment()
        return _geocoder


def _close_clients() -> None:
    global _graphhopper_client, _geocoder
    with _clients_lock:
        if _graphhopper_client is not None:
            _graphhopper_client.close()
            _graphhopper_client = None
        if _geocoder is not None:
            _geocoder.close()
            _geocoder = None


# ----------------------------------------------------------------- endpoints
router = APIRouter()


@router.get("/api/health")
def health() -> JSONResponse:
    _ensure_country_metadata()
    client = _optional_graphhopper_client()
    graphhopper_ok = client is not None and client.health()
    body = {
        "status": "ok" if graphhopper_ok else "degraded",
        "graphhopper": "ok" if graphhopper_ok else "unreachable",
        "countries": list(_countries.keys()),
        "default_country": _default_country,
        "routing_engine": "graphhopper",
        "graphhopper_configured": client is not None,
    }
    return JSONResponse(body, status_code=200 if graphhopper_ok else 503)


@router.get("/api/countries")
def list_countries() -> list[dict[str, Any]]:
    _ensure_country_metadata()
    return [_country_summary(country) for country in _countries.values()]


@router.get("/api/country")
def country_info(request: Request, country: str | None = Query(None)) -> Response:
    return _country_payload_response(request, _get_country(country))


@router.get("/api/city")
def city_info(request: Request, city: str | None = Query(None)) -> Response:
    # Kept for the existing public contract. Germany is the only production scope.
    key = "germany" if city and _normalize_scope(city) != "germany" else city
    return _country_payload_response(request, _get_country(key))


@router.post("/api/route")
def route(req: RouteRequest) -> dict[str, Any]:
    _check_points_in_area(req)
    return _get_graphhopper_client().route(_route_payload(req))


@router.post("/api/compare")
def compare(req: CompareRequest) -> dict[str, Any]:
    # GraphHopper computes the three presets in parallel. There is no per-preset
    # fallback: connectivity is identical across presets, so re-running them via
    # /api/route after a compare failure would only double the latency.
    _check_points_in_area(req)
    return _get_graphhopper_client().compare(_route_payload(req))


@router.get("/api/geocode")
def geocode(
    q: str = Query(..., min_length=2, max_length=200),
    limit: int = Query(5, ge=1, le=10),
    fallback: bool = Query(
        False, description="Allow the Nominatim fallback (explicit submit only, never typing)"
    ),
    lang: str | None = Query(None, pattern=LANG_PATTERN),
    lat: float | None = Query(None, ge=-90, le=90, allow_inf_nan=False, description="Bias"),
    lon: float | None = Query(None, ge=-180, le=180, allow_inf_nan=False, description="Bias"),
) -> list[dict[str, Any]]:
    country = _get_country(None)
    bias = (
        (lat, lon)
        if lat is not None and lon is not None
        else (
            country.centre["lat"],
            country.centre["lon"],
        )
    )
    return _get_geocoder().search(
        q,
        limit=limit,
        bbox=country.bbox,
        bias=bias,
        fallback=fallback,
        lang=lang,
        accept=country.area.contains if country.area is not None else None,
    )


@router.get("/api/reverse")
def reverse(
    lat: float = Query(..., ge=-90, le=90, allow_inf_nan=False),
    lon: float = Query(..., ge=-180, le=180, allow_inf_nan=False),
    lang: str | None = Query(None, pattern=LANG_PATTERN),
) -> dict[str, str]:
    return {"label": _get_geocoder().reverse(lat, lon, lang=lang)}


# ------------------------------------------------------------ error handlers
_LOC_PREFIXES = frozenset({"body", "query", "path", "header", "cookie"})


def _clean_validation_errors(exc: RequestValidationError) -> list[dict[str, Any]]:
    """Keep only JSON-safe fields (inputs may be inf/nan or arbitrary objects)."""
    cleaned = []
    for error in exc.errors():
        loc = [part if isinstance(part, int) else str(part) for part in error.get("loc", ())]
        cleaned.append(
            {
                "loc": loc,
                "msg": str(error.get("msg", "invalid value")).removeprefix("Value error, "),
                "type": str(error.get("type", "value_error")),
            }
        )
    return cleaned


def _describe_validation_error(error: dict[str, Any]) -> str:
    field = ".".join(str(p) for p in error["loc"] if p not in _LOC_PREFIXES)
    return f"{field}: {error['msg']}" if field else error["msg"]


def _point_of_errors(errors: list[dict[str, Any]]) -> str | None:
    """Return "start"/"end" when every error concerns that one route point."""
    points: set[str] = set()
    for error in errors:
        name = str(error["loc"][-1]) if error["loc"] else ""
        if name.startswith("start_"):
            points.add("start")
        elif name.startswith("end_"):
            points.add("end")
        else:
            return None
    return points.pop() if len(points) == 1 else None


async def _validation_error_handler(_request: Request, exc: RequestValidationError) -> JSONResponse:
    errors = _clean_validation_errors(exc)
    summary = "; ".join(_describe_validation_error(e) for e in errors[:3]) or "malformed input"
    if len(errors) > 3:
        summary += f" (+{len(errors) - 3} more)"
    payload: dict[str, Any] = {
        "detail": f"Invalid request: {summary}",
        "code": "invalid_input",
        "errors": errors,
    }
    point = _point_of_errors(errors)
    if point:
        payload["point"] = point
    return JSONResponse(payload, status_code=422)


async def _api_error_handler(_request: Request, exc: ApiError) -> JSONResponse:
    return JSONResponse(exc.to_payload(), status_code=exc.status_code)


async def _http_error_handler(_request: Request, exc: StarletteHTTPException) -> JSONResponse:
    code = {404: "not_found", 405: "method_not_allowed"}.get(exc.status_code, "http_error")
    detail = exc.detail if isinstance(exc.detail, str) else "Request failed."
    return JSONResponse(
        {"detail": detail, "code": code},
        status_code=exc.status_code,
        headers=getattr(exc, "headers", None),
    )


async def _unhandled_error_handler(_request: Request, _exc: Exception) -> JSONResponse:
    # Starlette re-raises after this handler, so the traceback is logged by the
    # server; the client only gets a generic message.
    return JSONResponse(ApiError("internal_error").to_payload(), status_code=500)


# ---------------------------------------------------------- logging/privacy
class QueryStringScrubber(logging.Filter):
    """Strip query strings (geocode queries, coordinates) from uvicorn access logs.

    uvicorn's access record args are ``(client, method, full_path, http_version, status)``.
    """

    def filter(self, record: logging.LogRecord) -> bool:
        args = record.args
        if isinstance(args, tuple) and len(args) >= 3 and isinstance(args[2], str):
            path = args[2]
            if "?" in path:
                record.args = (*args[:2], path.split("?", 1)[0], *args[3:])
        return True


def _access_log_enabled() -> bool:
    return env_flag("FASTAPI_ACCESS_LOG", True)


def _configure_private_logging() -> None:
    """Keep geocoding queries and coordinates out of the logs.

    * uvicorn access log: query strings stripped, or disabled entirely with
      ``FASTAPI_ACCESS_LOG=0``.
    * httpx/httpcore log every request URL (including ``q=``/``lat=``) at
      INFO/DEBUG, so they are capped at WARNING.
    """
    for name in ("httpx", "httpcore"):
        logging.getLogger(name).setLevel(logging.WARNING)
    access_logger = logging.getLogger("uvicorn.access")
    if not _access_log_enabled():
        access_logger.disabled = True
        return
    if not any(isinstance(f, QueryStringScrubber) for f in access_logger.filters):
        access_logger.addFilter(QueryStringScrubber())


def cors_allow_origins() -> list[str]:
    raw = os.getenv("CORS_ALLOW_ORIGINS", DEFAULT_CORS_ALLOW_ORIGINS)
    return [origin.strip().rstrip("/") for origin in raw.split(",") if origin.strip()]


# ----------------------------------------------------------------------- app
@asynccontextmanager
async def _lifespan(_app: FastAPI) -> AsyncIterator[None]:
    _configure_private_logging()
    _ensure_country_metadata()
    if _optional_graphhopper_client() is None:
        logger.warning("GRAPHHOPPER_BASE_URL is not set; routing will return upstream_unavailable")
    _get_geocoder()
    try:
        yield
    finally:
        _close_clients()


def create_app() -> FastAPI:
    application = FastAPI(title="Safe Cycling Routing API", version="1.1.0", lifespan=_lifespan)
    application.include_router(router)
    application.add_exception_handler(ApiError, _api_error_handler)
    application.add_exception_handler(RequestValidationError, _validation_error_handler)
    application.add_exception_handler(StarletteHTTPException, _http_error_handler)
    application.add_exception_handler(Exception, _unhandled_error_handler)
    application.add_middleware(GZipMiddleware, minimum_size=1000)
    application.add_middleware(
        CORSMiddleware,
        allow_origins=cors_allow_origins(),
        allow_methods=["GET", "POST", "OPTIONS"],
        allow_headers=["Content-Type"],
    )
    return application


app = create_app()


def main() -> None:
    parser = argparse.ArgumentParser(description="Safe Cycling GraphHopper API adapter")
    parser.add_argument(
        "--port", type=int, default=int(os.getenv("FASTAPI_PORT", "8000")), help="Port"
    )
    parser.add_argument(
        "--host",
        default=os.getenv("FASTAPI_HOST", DEFAULT_HOST),
        help="Host to bind to (default 127.0.0.1; put a reverse proxy in front for public use)",
    )
    parser.add_argument(
        "--country",
        default="germany",
        help="Default country scope. Only 'germany' is currently supported.",
    )
    parser.add_argument(
        "--graphhopper-url",
        default=None,
        help="Base URL for the GraphHopper safe-cycling service",
    )
    args = parser.parse_args()

    logging.basicConfig(
        level=os.getenv("LOG_LEVEL", "INFO").upper(),
        format="%(asctime)s %(levelname)s %(name)s %(message)s",
    )
    _configure_private_logging()

    global _default_country
    _default_country = _normalize_scope(args.country)
    if _default_country != "germany":
        raise SystemExit("Only country='germany' is supported in the production backend")
    if args.graphhopper_url:
        os.environ["GRAPHHOPPER_BASE_URL"] = args.graphhopper_url

    _load_country_metadata()

    import uvicorn

    uvicorn.run(app, host=args.host, port=args.port, access_log=_access_log_enabled())


if __name__ == "__main__":
    main()
