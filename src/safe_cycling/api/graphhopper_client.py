"""FastAPI-side client for the Safe Cycling GraphHopper service.

One instance owns a keep-alive ``httpx.Client`` that is shared by all requests
(create it at application startup and ``close()`` it at shutdown).

Upstream errors are translated into :class:`GraphHopperRoutingError`, which
carries a code from the frontend error contract (see ``errors.py``). The Java
service emits ``{"message", "code", "point"?}``; older builds emitted
``{"error": "..."}`` with HTTP 404 (no route / point not found) or 400 (anything
else). Both shapes are understood. Raw upstream bodies are only logged.
"""

from __future__ import annotations

import logging
import os
import re
from dataclasses import dataclass
from typing import Any

import httpx

from safe_cycling.api.env import env_float
from safe_cycling.api.errors import ERROR_STATUS, ApiError, PointName

logger = logging.getLogger("routing_server.graphhopper")

DEFAULT_ROUTE_TIMEOUT_SECONDS = 60.0
COMPARE_TIMEOUT_MARGIN_SECONDS = 5.0
DEFAULT_HEALTH_TIMEOUT_SECONDS = 2.0
DEFAULT_CONNECT_TIMEOUT_SECONDS = 5.0

_LEGACY_POINT_NOT_FOUND = re.compile(r"Cannot find point (\d+)", re.IGNORECASE)


class GraphHopperRoutingError(ApiError):
    """GraphHopper could not return a route; ``code`` follows the API contract."""

    def __init__(
        self,
        code: str,
        detail: str | None = None,
        *,
        point: PointName | None = None,
        upstream_status: int | None = None,
    ) -> None:
        super().__init__(code, detail, point=point)
        self.upstream_status = upstream_status


@dataclass(frozen=True)
class GraphHopperClientConfig:
    base_url: str
    route_path: str = "/api/route"
    compare_path: str = "/api/compare"
    health_path: str = "/api/health"
    route_timeout_seconds: float = DEFAULT_ROUTE_TIMEOUT_SECONDS
    compare_timeout_seconds: float = DEFAULT_ROUTE_TIMEOUT_SECONDS + COMPARE_TIMEOUT_MARGIN_SECONDS
    health_timeout_seconds: float = DEFAULT_HEALTH_TIMEOUT_SECONDS
    connect_timeout_seconds: float = DEFAULT_CONNECT_TIMEOUT_SECONDS
    max_connections: int = 20

    @property
    def route_url(self) -> str:
        return _join_url(self.base_url, self.route_path)

    @property
    def compare_url(self) -> str:
        return _join_url(self.base_url, self.compare_path)

    @property
    def health_url(self) -> str:
        return _join_url(self.base_url, self.health_path)

    @property
    def timeout_seconds(self) -> float:
        """Backwards-compatible alias for the route timeout."""
        return self.route_timeout_seconds

    @classmethod
    def from_environment(cls) -> GraphHopperClientConfig:
        base_url = os.getenv("GRAPHHOPPER_BASE_URL", "").strip()
        if not base_url:
            raise GraphHopperRoutingError(
                "upstream_unavailable",
                "The routing service is not configured.",
            )
        # GRAPHHOPPER_TIMEOUT_SECONDS is the historical single knob; it still
        # sets the route timeout when the specific variable is absent.
        legacy = env_float(
            "GRAPHHOPPER_TIMEOUT_SECONDS", DEFAULT_ROUTE_TIMEOUT_SECONDS, positive=True
        )
        route_timeout = env_float("GRAPHHOPPER_ROUTE_TIMEOUT_SECONDS", legacy, positive=True)
        return cls(
            base_url=base_url,
            route_path=os.getenv("GRAPHHOPPER_ROUTE_PATH", "/api/route"),
            compare_path=os.getenv("GRAPHHOPPER_COMPARE_PATH", "/api/compare"),
            health_path=os.getenv("GRAPHHOPPER_HEALTH_PATH", "/api/health"),
            route_timeout_seconds=route_timeout,
            compare_timeout_seconds=env_float(
                "GRAPHHOPPER_COMPARE_TIMEOUT_SECONDS",
                route_timeout + COMPARE_TIMEOUT_MARGIN_SECONDS,
                positive=True,
            ),
            health_timeout_seconds=env_float(
                "GRAPHHOPPER_HEALTH_TIMEOUT_SECONDS", DEFAULT_HEALTH_TIMEOUT_SECONDS, positive=True
            ),
        )


class GraphHopperRoutingClient:
    """Proxy to the GraphHopper-backed safe-cycling routing service.

    The GraphHopper service preserves the public Safe Cycling response
    contracts for /api/route and /api/compare, so the frontend stays unchanged.
    """

    def __init__(
        self,
        config: GraphHopperClientConfig,
        *,
        client: httpx.Client | None = None,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        self.config = config
        self._owns_client = client is None
        self._client = client or httpx.Client(
            transport=transport,
            timeout=self._timeout(config.route_timeout_seconds),
            limits=httpx.Limits(
                max_connections=config.max_connections,
                max_keepalive_connections=config.max_connections,
            ),
        )

    @classmethod
    def from_environment(
        cls, *, transport: httpx.BaseTransport | None = None
    ) -> GraphHopperRoutingClient:
        return cls(GraphHopperClientConfig.from_environment(), transport=transport)

    def close(self) -> None:
        if self._owns_client:
            self._client.close()

    def route(self, payload: dict[str, Any]) -> dict[str, Any]:
        return self._post_feature(
            "route", self.config.route_url, payload, self.config.route_timeout_seconds
        )

    def compare(self, payload: dict[str, Any]) -> dict[str, Any]:
        return self._post_feature(
            "compare", self.config.compare_url, payload, self.config.compare_timeout_seconds
        )

    def health(self) -> bool:
        """Return True when GraphHopper answers its health endpoint with HTTP 200."""
        try:
            response = self._client.get(
                self.config.health_url,
                timeout=self._timeout(self.config.health_timeout_seconds),
            )
        except httpx.HTTPError as exc:
            logger.warning("GraphHopper health check failed: %s", type(exc).__name__)
            return False
        if response.status_code != 200:
            logger.warning("GraphHopper health check returned HTTP %d", response.status_code)
            return False
        return True

    def _timeout(self, seconds: float) -> httpx.Timeout:
        return httpx.Timeout(seconds, connect=min(self.config.connect_timeout_seconds, seconds))

    def _post_feature(
        self, operation: str, url: str, payload: dict[str, Any], timeout_seconds: float
    ) -> dict[str, Any]:
        try:
            response = self._client.post(url, json=payload, timeout=self._timeout(timeout_seconds))
        except httpx.PoolTimeout as exc:
            logger.warning("GraphHopper %s: connection pool exhausted", operation)
            raise GraphHopperRoutingError("busy") from exc
        except (httpx.ConnectError, httpx.ConnectTimeout) as exc:
            # Could not even open a connection: the service is down/unreachable.
            logger.error("GraphHopper %s unreachable: %s", operation, type(exc).__name__)
            raise GraphHopperRoutingError("upstream_unavailable") from exc
        except httpx.TimeoutException as exc:
            logger.warning(
                "GraphHopper %s timed out after %.0f s (%s)",
                operation,
                timeout_seconds,
                type(exc).__name__,
            )
            raise GraphHopperRoutingError("timeout") from exc
        except httpx.HTTPError as exc:
            logger.error("GraphHopper %s unreachable: %s", operation, type(exc).__name__)
            raise GraphHopperRoutingError("upstream_unavailable") from exc

        if response.status_code >= 400:
            error = error_from_response(response)
            log = logger.error if error.code == "internal_error" else logger.warning
            log(
                "GraphHopper %s returned HTTP %d -> %s",
                operation,
                response.status_code,
                error.code,
            )
            raise error

        try:
            data = response.json()
        except ValueError as exc:
            logger.error("GraphHopper %s returned invalid JSON", operation)
            raise GraphHopperRoutingError(
                "internal_error", "Unexpected response from the routing service."
            ) from exc

        return _normalize_graphhopper_response(data, payload)


def error_from_response(response: httpx.Response) -> GraphHopperRoutingError:
    """Map a GraphHopper error response (new or legacy shape) onto the contract."""
    status = response.status_code
    try:
        body: Any = response.json()
    except ValueError:
        body = None

    code: str | None = None
    point: PointName | None = None
    message: str | None = None
    if isinstance(body, dict):
        raw_code = body.get("code")
        code = raw_code if isinstance(raw_code, str) else None
        raw_point = body.get("point")
        point = raw_point if raw_point in ("start", "end") else None
        for key in ("message", "error"):
            if isinstance(body.get(key), str):
                message = body[key]
                break
    if message:
        # May contain coordinates: keep it out of the default (INFO) log.
        logger.debug("GraphHopper error body (HTTP %d): %.300s", status, message)

    if code in ERROR_STATUS:
        return GraphHopperRoutingError(code, point=point, upstream_status=status)

    legacy_code, legacy_point = _legacy_error_code(status, message)
    return GraphHopperRoutingError(legacy_code, point=point or legacy_point, upstream_status=status)


def _legacy_error_code(status: int, message: str | None) -> tuple[str, PointName | None]:
    """Best-effort mapping for builds that predate the ``code`` field."""
    if status == 404:
        match = _LEGACY_POINT_NOT_FOUND.search(message or "")
        if match:
            return "point_not_found", "start" if match.group(1) == "0" else "end"
        return "no_route", None
    if status in (408, 504):
        return "timeout", None
    if status in (429, 503):
        return "busy", None
    if status == 502:
        return "upstream_unavailable", None
    if 400 <= status < 500:
        return "invalid_input", None
    return "internal_error", None


def _normalize_graphhopper_response(
    data: Any,
    payload: dict[str, Any],
) -> dict[str, Any]:
    """Accept the safe-cycling contract and a minimal built-in GH fallback."""
    if not isinstance(data, dict):
        raise GraphHopperRoutingError(
            "internal_error", "Unexpected response from the routing service."
        )
    if data.get("type") in {"Feature", "FeatureCollection"}:
        return data

    paths = data.get("paths")
    if isinstance(paths, list) and paths:
        path = paths[0]
        points = path.get("points", {})
        if points.get("type") != "LineString":
            logger.error("Built-in GraphHopper response must use points_encoded=false")
            raise GraphHopperRoutingError(
                "internal_error", "Unexpected response from the routing service."
            )
        distance = float(path.get("distance", 0.0) or 0.0)
        time_ms = float(path.get("time", 0.0) or 0.0)
        return {
            "type": "Feature",
            "geometry": points,
            "properties": {
                "total_length_m": round(distance, 1),
                "estimated_time_min": round(time_ms / 60000.0),
                "num_segments": len(points.get("coordinates", [])),
                "sum_adjusted_score": None,
                "mean_score_per_segment": None,
                "exposure_length_weighted": None,
                "mean_score_per_meter": None,
                "safe_distance_share": None,
                "x": payload.get("x"),
                "y": payload.get("y"),
                "source": "graphhopper",
                "warning": "GraphHopper response did not include safe-cycling score stats",
            },
        }

    logger.error("Unsupported GraphHopper response shape (keys: %s)", sorted(data)[:10])
    raise GraphHopperRoutingError("internal_error", "Unexpected response from the routing service.")


def _join_url(base_url: str, path: str) -> str:
    return f"{base_url.rstrip('/')}/{path.lstrip('/')}"
