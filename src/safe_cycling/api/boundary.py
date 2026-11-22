"""Germany routing-area boundary: validation geometry and display payload.

The BKG VG250 ``vg250_sta`` layer contains land *and* water features. The
``gf`` (Geofaktor) attribute distinguishes them:

* ``gf`` 1/2 -- water areas (North Sea / Baltic coastal waters, Lake Constance)
* ``gf`` 3/4 -- land areas (4 = mainland with municipalities, 3 = unincorporated
  islands and sandbanks)

Only land is used. The full-resolution land geometry validates route points;
a simplified, coordinate-rounded copy is shipped to the frontend for display.
Features without a ``gf`` attribute (e.g. hand-made test files) count as land.
"""

from __future__ import annotations

import gzip
import json
import logging
import re
import threading
from collections.abc import Iterable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import shapely
from shapely.geometry import mapping, shape
from shapely.geometry.base import BaseGeometry

logger = logging.getLogger("routing_server.boundary")

LAND_GEOFACTORS = frozenset({3, 4})
DEFAULT_DISPLAY_TOLERANCE_DEG = 0.001
# Points within this distance of the full-resolution land boundary are accepted.
# It is larger than the display simplification tolerance, so every point inside
# the boundary drawn on the map is also accepted by the server.
DEFAULT_VALIDATION_TOLERANCE_DEG = 0.0015
DEFAULT_COORDINATE_DECIMALS = 5


@dataclass
class GermanyBoundary:
    """Prepared land geometry plus the cached display GeoJSON."""

    bbox: dict[str, float]
    land: BaseGeometry | None = None
    display_geojson: dict[str, Any] | None = None
    validation_tolerance_deg: float = DEFAULT_VALIDATION_TOLERANCE_DEG
    stats: dict[str, int] = field(default_factory=dict)
    # GEOS prepared geometries build their indexes lazily and are not documented
    # as thread-safe; checks take microseconds, so serialize them.
    _lock: threading.Lock = field(default_factory=threading.Lock, repr=False, compare=False)

    def contains(self, lat: float, lon: float) -> bool:
        """Return True when (lat, lon) lies on German land (with tolerance).

        Falls back to the bounding box when no boundary geometry is loaded.
        """
        if self.land is None:
            return (
                self.bbox["south"] <= lat <= self.bbox["north"]
                and self.bbox["west"] <= lon <= self.bbox["east"]
            )
        with self._lock:
            if shapely.intersects_xy(self.land, lon, lat):
                return True
            if self.validation_tolerance_deg <= 0:
                return False
            distance = self.land.distance(shapely.Point(lon, lat))
        return bool(distance <= self.validation_tolerance_deg)


def load_germany_boundary(
    path: Path,
    *,
    fallback_bbox: dict[str, float],
    display_tolerance_deg: float = DEFAULT_DISPLAY_TOLERANCE_DEG,
    validation_tolerance_deg: float = DEFAULT_VALIDATION_TOLERANCE_DEG,
    decimals: int = DEFAULT_COORDINATE_DECIMALS,
) -> GermanyBoundary:
    """Load the VG250 GeoJSON and derive validation + display geometries.

    Any problem (missing file, invalid JSON, no land features) degrades to a
    bbox-only boundary and logs a warning instead of failing startup.
    """
    if not path.exists():
        logger.warning("Germany boundary file not found: %s; using bbox fallback", path)
        return GermanyBoundary(bbox=dict(fallback_bbox))

    try:
        raw = path.read_bytes()
        geojson = json.loads(raw)
        land_features = [f for f in _iter_features(geojson) if _is_land(f)]
        geometries = [_valid(shape(f["geometry"])) for f in land_features]
        geometries = [g for g in geometries if not g.is_empty]
        if not geometries:
            raise ValueError("no land features with geometry")
        land = shapely.union_all(geometries)
    except Exception as exc:  # noqa: BLE001 - degrade gracefully on any bad input
        logger.warning("Could not load Germany boundary %s: %s; using bbox fallback", path, exc)
        return GermanyBoundary(bbox=dict(fallback_bbox))

    shapely.prepare(land)
    display = land.simplify(display_tolerance_deg, preserve_topology=True)
    west, south, east, north = land.bounds
    bbox = {
        "north": round(north, decimals),
        "south": round(south, decimals),
        "east": round(east, decimals),
        "west": round(west, decimals),
    }
    properties: dict[str, Any] = {"name": "Deutschland", "source": "BKG VG250 (land, simplified)"}
    attribution = _attribution(geojson)
    if attribution:
        properties["attribution"] = attribution

    display_geojson = {
        "type": "FeatureCollection",
        "features": [
            {
                "type": "Feature",
                "properties": properties,
                "geometry": _rounded_geometry(display, decimals),
            }
        ],
    }
    stats = {
        "raw_bytes": len(raw),
        "raw_features": len(list(_iter_features(geojson))),
        "land_features": len(land_features),
        "full_vertices": int(shapely.get_num_coordinates(land)),
        "display_vertices": int(shapely.get_num_coordinates(display)),
    }
    logger.info(
        "Loaded Germany land boundary: %d/%d features, %d -> %d vertices for display",
        stats["land_features"],
        stats["raw_features"],
        stats["full_vertices"],
        stats["display_vertices"],
    )
    return GermanyBoundary(
        bbox=bbox,
        land=land,
        display_geojson=display_geojson,
        validation_tolerance_deg=validation_tolerance_deg,
        stats=stats,
    )


def encode_json(payload: Any) -> tuple[bytes, bytes]:
    """Serialize a payload once and return (raw JSON bytes, gzip bytes)."""
    body = json.dumps(payload, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    return body, gzip.compress(body, compresslevel=9, mtime=0)


def _iter_features(geojson: dict[str, Any]) -> Iterable[dict[str, Any]]:
    kind = geojson.get("type")
    if kind == "FeatureCollection":
        for feature in geojson.get("features", []):
            if isinstance(feature, dict) and isinstance(feature.get("geometry"), dict):
                yield feature
    elif kind == "Feature" and isinstance(geojson.get("geometry"), dict):
        yield geojson
    elif kind in {"Polygon", "MultiPolygon"}:
        yield {"type": "Feature", "properties": {}, "geometry": geojson}


def _is_land(feature: dict[str, Any]) -> bool:
    if feature["geometry"].get("type") not in {"Polygon", "MultiPolygon"}:
        return False
    gf = (feature.get("properties") or {}).get("gf")
    if gf is None:
        return True
    try:
        return int(gf) in LAND_GEOFACTORS
    except (TypeError, ValueError):
        return False


def _valid(geometry: BaseGeometry) -> BaseGeometry:
    """Repair invalid input (the VG250 mainland polygon is invalid) and keep areas only.

    ``make_valid`` may return a GeometryCollection that also holds collapsed
    line fragments; only polygonal parts are relevant for a boundary.
    """
    if geometry.is_valid:
        return geometry
    repaired = shapely.make_valid(geometry)
    if repaired.geom_type in {"Polygon", "MultiPolygon"}:
        return repaired
    parts = [
        part
        for part in shapely.get_parts(repaired)
        if part.geom_type in {"Polygon", "MultiPolygon"}
    ]
    return shapely.union_all(parts) if parts else shapely.Polygon()


def _rounded_geometry(geometry: BaseGeometry, decimals: int) -> dict[str, Any]:
    geo = mapping(geometry)
    polygons: list[Any]
    if geo["type"] == "Polygon":
        polygons = [geo["coordinates"]]
    elif geo["type"] == "MultiPolygon":
        polygons = list(geo["coordinates"])
    elif geo["type"] == "GeometryCollection":
        polygons = []
        for part in getattr(geometry, "geoms", []):
            if part.geom_type in {"Polygon", "MultiPolygon"}:
                polygons.extend(_rounded_geometry(part, decimals)["coordinates"])
        return {"type": "MultiPolygon", "coordinates": polygons}
    else:
        return {"type": "MultiPolygon", "coordinates": []}

    rounded_polygons = []
    for rings in polygons:
        exterior = _round_ring(rings[0], decimals)
        if len(exterior) < 4:
            continue  # the polygon collapsed to a line/point after rounding
        holes = [_round_ring(ring, decimals) for ring in rings[1:]]
        rounded_polygons.append([exterior, *(hole for hole in holes if len(hole) >= 4)])
    return {"type": "MultiPolygon", "coordinates": rounded_polygons}


def _round_ring(ring: Iterable[Iterable[float]], decimals: int) -> list[list[float]]:
    out: list[list[float]] = []
    for coord in ring:
        lon, lat = coord[0], coord[1]  # type: ignore[index]
        point = [round(float(lon), decimals), round(float(lat), decimals)]
        if not out or out[-1] != point:
            out.append(point)
    if out and out[0] != out[-1]:
        out.append(out[0])
    return out


def _attribution(geojson: dict[str, Any]) -> str | None:
    """BKG requires ``© BKG (<year of data access>) dl-de/by-2-0``.

    The WFS response carries the access time in ``timeStamp``; files without it
    (e.g. hand-made test boundaries) get no attribution.
    """
    stamp = geojson.get("timeStamp")
    match = re.match(r"(\d{4})", stamp) if isinstance(stamp, str) else None
    if match is None:
        return None
    return f"© BKG ({match.group(1)}) dl-de/by-2-0"
