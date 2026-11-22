"""Error contract shared by the FastAPI adapter and its upstream clients.

Every error the adapter returns to the frontend is JSON of the form::

    {"detail": "<English message>", "code": "<code>", "point": "start" | "end"}

``point`` is only present when the error refers to one of the two route
points. ``detail`` is always a plain string that is safe to show to users: raw
upstream bodies, stack traces and socket errors are logged server-side only.
"""

from __future__ import annotations

from typing import Any, Literal

PointName = Literal["start", "end"]

ERROR_STATUS: dict[str, int] = {
    "invalid_input": 422,
    "outside_area": 422,
    "point_not_found": 422,
    "route_too_long": 422,
    "no_route": 404,
    "timeout": 504,
    "busy": 503,
    "upstream_unavailable": 503,
    "internal_error": 500,
    # Unknown resource (e.g. an unsupported country or an unknown URL path).
    "not_found": 404,
}

_DEFAULT_DETAIL: dict[str, str] = {
    "invalid_input": "Invalid request.",
    "outside_area": "The selected point is outside the supported area (Germany).",
    "point_not_found": (
        "No cyclable road was found near one of the points. "
        "Try moving it closer to a street or path."
    ),
    "route_too_long": "The start and destination exceed the straight-line distance limit.",
    "no_route": (
        "No bike route was found between these points. They may not be connected "
        "by cyclable roads (for example, an island without a bridge)."
    ),
    "timeout": ("The route calculation took too long. Try points that are closer together."),
    "busy": "The routing service is busy right now. Please try again in a moment.",
    "upstream_unavailable": (
        "The routing service is currently unavailable. Please try again later."
    ),
    "internal_error": "Something went wrong while processing the request.",
    "not_found": "Not found.",
}

_POINT_DETAIL: dict[tuple[str, str], str] = {
    ("outside_area", "start"): "The start point is outside the supported area (Germany).",
    ("outside_area", "end"): "The end point is outside the supported area (Germany).",
    ("point_not_found", "start"): (
        "No cyclable road was found near the start point. "
        "Try moving it closer to a street or path."
    ),
    ("point_not_found", "end"): (
        "No cyclable road was found near the end point. "
        "Try moving it closer to a street or path."
    ),
}


def default_detail(code: str, point: str | None = None) -> str:
    """Return the user-facing message for an error code (and optional point)."""
    if point is not None and (code, point) in _POINT_DETAIL:
        return _POINT_DETAIL[(code, point)]
    return _DEFAULT_DETAIL.get(code, _DEFAULT_DETAIL["internal_error"])


class ApiError(Exception):
    """An error that maps 1:1 onto the frontend error contract."""

    def __init__(
        self,
        code: str,
        detail: str | None = None,
        *,
        point: PointName | None = None,
        status_code: int | None = None,
    ) -> None:
        if code not in ERROR_STATUS:
            code = "internal_error"
        self.code = code
        self.point: PointName | None = point
        self.detail = detail or default_detail(code, point)
        self.status_code = status_code or ERROR_STATUS[code]
        super().__init__(self.detail)

    def to_payload(self) -> dict[str, Any]:
        payload: dict[str, Any] = {"detail": self.detail, "code": self.code}
        if self.point is not None:
            payload["point"] = self.point
        return payload
