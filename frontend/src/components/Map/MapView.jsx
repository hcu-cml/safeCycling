import React, { memo, useEffect, useMemo, useRef } from 'react';
import { MapContainer, Marker, Polyline, Polygon, useMapEvents, useMap } from 'react-leaflet';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { Box, useTheme } from '@mui/material';
import BaseMapLayer from './BaseMapLayer';
import { BASEMAP_BACKGROUND } from './mapStyle';
import { startIcon, endIcon } from './markers';
import ThemeToggleButton from '../Controls/ThemeToggleButton';
import { ROUTE_CASING, ROUTE_META, getPriorityColor } from '../../theme/routeColors';
import { coeffsToSlider } from '../../utils/priority';
import { boundaryGeometries } from '../../utils/geometry';

// Germany — initial view until /api/country delivers the real bbox.
const INITIAL_BOUNDS = [[47.27, 5.87], [55.06, 15.04]];

const WORLD_RING = [[-90, -180], [-90, 180], [90, 180], [90, -180]];

function ClickHandler({ onClick }) {
    useMapEvents({
        click(e) {
            onClick({ lat: e.latlng.lat, lon: e.latlng.lng });
        },
    });
    return null;
}

/**
 * Applies maxBounds/minZoom and fits the routing area once its bbox arrives
 * (MapContainer ignores prop changes after the initial mount).
 */
function BoundsController({ bbox }) {
    const map = useMap();
    const fitted = useRef(false);

    useEffect(() => {
        if (!bbox || ![bbox.north, bbox.south, bbox.east, bbox.west].every(Number.isFinite)) return;
        const span = Math.max(Math.abs(bbox.north - bbox.south), Math.abs(bbox.east - bbox.west));
        const pad = span > 3 ? 0.35 : 0.02;
        map.setMaxBounds(L.latLngBounds(
            [bbox.south - pad, bbox.west - pad],
            [bbox.north + pad, bbox.east + pad],
        ));
        map.options.maxBoundsViscosity = 1.0;
        map.setMinZoom(span > 3 ? 5 : 10);

        if (!fitted.current) {
            fitted.current = true;
            map.fitBounds([[bbox.south, bbox.west], [bbox.north, bbox.east]], { animate: false });
        }
    }, [bbox, map]);

    return null;
}

function exteriorRings(boundary) {
    const rings = [];
    for (const geometry of boundaryGeometries(boundary)) {
        const polygons = geometry.type === 'Polygon'
            ? [geometry.coordinates]
            : geometry.type === 'MultiPolygon' ? geometry.coordinates || [] : [];
        for (const polygon of polygons) {
            const exterior = polygon?.[0];
            if (exterior && exterior.length >= 3) rings.push(exterior.map(([lon, lat]) => [lat, lon]));
        }
    }
    return rings;
}

const BOUNDARY_ATTRIBUTION = [
    '&copy; <a href="https://www.bkg.bund.de">BKG</a> (2026)',
    '<a href="https://www.govdata.de/dl-de/by-2-0">dl-de/by-2-0</a>',
    '<a href="https://sgx.geodatenzentrum.de/web_public/gdz/datenquellen/datenquellen_vg_nuts.pdf">Data sources</a>',
    '(adapted)',
].join(' ');

/** Dims everything outside the routing area. */
const BoundaryOverlay = memo(function BoundaryOverlay({ boundary, polygon, bbox, isDark }) {
    const positions = useMemo(() => {
        const holes = exteriorRings(boundary);
        if (holes.length === 0 && polygon && polygon.length >= 3) {
            holes.push(polygon.map(([lon, lat]) => [lat, lon]));
        } else if (holes.length === 0 && bbox && Number.isFinite(bbox.north)) {
            holes.push([
                [bbox.south, bbox.west],
                [bbox.north, bbox.west],
                [bbox.north, bbox.east],
                [bbox.south, bbox.east],
            ]);
        }
        return holes.length ? [WORLD_RING, ...holes] : null;
    }, [boundary, polygon, bbox]);

    const pathOptions = useMemo(() => ({
        fillColor: isDark ? '#000' : '#f0f0f0',
        fillOpacity: isDark ? 0.5 : 0.55,
        stroke: true,
        color: isDark ? 'rgba(129, 199, 132, 0.6)' : 'rgba(46, 125, 50, 0.6)',
        weight: 2,
        dashArray: '6 4',
    }), [isDark]);

    if (!positions) return null;
    return (
        <Polygon
            positions={positions}
            pathOptions={pathOptions}
            interactive={false}
            attribution={BOUNDARY_ATTRIBUTION}
        />
    );
});

function InvalidateSize() {
    const map = useMap();
    useEffect(() => {
        const observer = new ResizeObserver(() => map.invalidateSize());
        observer.observe(map.getContainer());
        return () => observer.disconnect();
    }, [map]);
    return null;
}

function fitPadding(isMobile, insets) {
    return isMobile
        ? { paddingTopLeft: [24, (insets?.top || 0) + 24], paddingBottomRight: [24, (insets?.bottom || 0) + 24] }
        : { paddingTopLeft: [48, 48], paddingBottomRight: [48, 48] };
}

function toLatLngLines(geometry) {
    if (!geometry?.coordinates) return [];
    const lines = geometry.type === 'LineString'
        ? [geometry.coordinates]
        : geometry.type === 'MultiLineString' ? geometry.coordinates : [];
    return lines
        .map((line) => line
            .filter(([lon, lat]) => Number.isFinite(lat) && Number.isFinite(lon))
            .map(([lon, lat]) => [lat, lon]))
        .filter((line) => line.length >= 2);
}

function endpointsKey(feature) {
    const lines = toLatLngLines(feature?.geometry);
    if (!lines.length) return null;
    const first = lines[0][0];
    const lastLine = lines[lines.length - 1];
    const last = lastLine[lastLine.length - 1];
    return [...first, ...last].map((v) => v.toFixed(5)).join(',');
}

/**
 * Fits the view to a new result. Re-fits when the endpoints change (or after
 * a reset), or when the new route doesn't fit in the current view — so
 * slider tweaks don't keep jumping the map around.
 */
function RouteBoundsController({ route, compareRoutes, isMobile, insets }) {
    const map = useMap();
    const lastKey = useRef(null);
    const insetsRef = useRef(insets);
    insetsRef.current = insets;

    useEffect(() => {
        const features = route ? [route] : compareRoutes?.features || [];
        if (features.length === 0) {
            lastKey.current = null;
            return;
        }
        const bounds = L.latLngBounds([]);
        features.forEach((f) => toLatLngLines(f.geometry).forEach((line) => line.forEach((p) => bounds.extend(p))));
        if (!bounds.isValid()) return;

        const key = endpointsKey(features[0]);
        if (key === lastKey.current && map.getBounds().contains(bounds)) return;
        lastKey.current = key;

        map.fitBounds(bounds, {
            animate: true,
            duration: 0.45,
            maxZoom: 17,
            ...fitPadding(isMobile, insetsRef.current),
        });
    }, [route, compareRoutes, isMobile, map]);

    return null;
}

/** Flies to a searched place, or fits both points. */
function FocusController({ request, isMobile, insets }) {
    const map = useMap();
    const insetsRef = useRef(insets);
    insetsRef.current = insets;

    useEffect(() => {
        const points = request?.points;
        if (!points?.length) return;
        if (points.length === 1) {
            map.flyTo([points[0].lat, points[0].lon], Math.max(map.getZoom(), 15), { duration: 0.8 });
        } else {
            map.flyToBounds(points.map((p) => [p.lat, p.lon]), {
                duration: 0.8,
                maxZoom: 16,
                ...fitPadding(isMobile, insetsRef.current),
            });
        }
    }, [request, isMobile, map]);

    return null;
}

/** A route line drawn over a contrasting casing for legibility on any base map. */
const RouteLine = memo(function RouteLine({ lines, color, casing, weight, opacity = 1, dashed = false }) {
    const casingOptions = useMemo(() => ({
        color: casing,
        weight: weight + 4,
        opacity: 0.85 * opacity,
        lineCap: 'round',
        lineJoin: 'round',
    }), [casing, weight, opacity]);
    const lineOptions = useMemo(() => ({
        color,
        weight,
        opacity,
        lineCap: dashed ? 'butt' : 'round',
        lineJoin: 'round',
        dashArray: dashed ? '10 8' : null,
    }), [color, weight, opacity, dashed]);

    return (
        <>
            <Polyline positions={lines} pathOptions={casingOptions} interactive={false} />
            <Polyline positions={lines} pathOptions={lineOptions} interactive={false} />
        </>
    );
});

const SingleRoute = memo(function SingleRoute({ route, casing }) {
    const lines = useMemo(() => toLatLngLines(route.geometry), [route]);
    // Colour from the coefficients the route was computed with, not the live slider.
    const color = useMemo(() => {
        const p = route.properties || {};
        const value = coeffsToSlider(p.x ?? p.effective_x, p.y ?? p.effective_y);
        return value == null ? ROUTE_META.balanced.color : getPriorityColor(value);
    }, [route]);
    if (!lines.length) return null;
    return <RouteLine lines={lines} color={color} casing={casing} weight={5} />;
});

// Drawn bottom-to-top: the dashed fastest route goes on top so overlapping
// routes stay visible through its gaps.
const COMPARE_DRAW_ORDER = ['safest', 'balanced', 'fastest'];

const CompareRoutes = memo(function CompareRoutes({ compareRoutes, highlighted, casing }) {
    const routes = useMemo(() => {
        const byLabel = new Map();
        for (const feature of compareRoutes?.features || []) {
            const label = feature.properties?.label;
            if (ROUTE_META[label]) byLabel.set(label, toLatLngLines(feature.geometry));
        }
        return COMPARE_DRAW_ORDER
            .filter((label) => byLabel.get(label)?.length)
            .map((label) => ({ label, lines: byLabel.get(label) }));
    }, [compareRoutes]);

    const ordered = highlighted
        ? [...routes.filter((r) => r.label !== highlighted), ...routes.filter((r) => r.label === highlighted)]
        : routes;

    // Keyed on the highlight so Leaflet re-adds the layers in the new z-order.
    return (
        <React.Fragment key={highlighted || 'none'}>
            {ordered.map(({ label, lines }) => {
                const meta = ROUTE_META[label];
                const isHighlighted = highlighted === label;
                return (
                    <RouteLine
                        key={label}
                        lines={lines}
                        color={meta.color}
                        casing={casing}
                        dashed={meta.dashed}
                        weight={isHighlighted ? 7 : 5}
                        opacity={highlighted && !isHighlighted ? 0.45 : 1}
                    />
                );
            })}
        </React.Fragment>
    );
});

function PointMarker({ which, position, onDragEnd }) {
    const markerRef = useRef(null);
    const latLng = useMemo(() => [position.lat, position.lon], [position.lat, position.lon]);

    const handlers = useMemo(() => ({
        dragend() {
            const marker = markerRef.current;
            if (!marker) return;
            const { lat, lng } = marker.getLatLng();
            const accepted = onDragEnd?.(which, { lat, lon: lng });
            // Snap back if the new spot was rejected (e.g. outside Germany).
            if (accepted === false) marker.setLatLng(latLng);
        },
    }), [onDragEnd, which, latLng]);

    const name = which === 'start' ? 'Start' : 'Destination';
    const description = `${name}: ${position.label} (drag to move)`;

    // Leaflet only reads `title` at creation; keep it in sync with the label.
    useEffect(() => {
        const el = markerRef.current?.getElement();
        if (!el) return;
        el.setAttribute('title', description);
        el.setAttribute('aria-label', description);
    }, [description]);

    return (
        <Marker
            ref={markerRef}
            position={latLng}
            icon={which === 'start' ? startIcon : endIcon}
            draggable
            autoPan
            eventHandlers={handlers}
            title={description}
            zIndexOffset={which === 'end' ? 100 : 0}
        />
    );
}

function MapView({
    bbox,
    polygon,
    boundary,
    startPosition,
    endPosition,
    route,
    compareRoutes,
    highlightedRoute,
    focusRequest,
    onMapClick,
    onMarkerDragEnd,
    isMobile = false,
    insets,
}) {
    const theme = useTheme();
    const mode = theme.palette.mode;
    const isDark = mode === 'dark';
    const casing = isDark ? ROUTE_CASING.dark : ROUTE_CASING.light;

    return (
        <Box
            sx={{ position: 'relative', width: '100%', height: '100%' }}
            style={{ '--sc-bottom-inset': `${isMobile ? insets?.bottom || 0 : 0}px` }}
        >
            <MapContainer
                bounds={INITIAL_BOUNDS}
                maxZoom={19}
                zoomControl={!isMobile}
                style={{
                    width: '100%',
                    height: '100%',
                    borderRadius: isMobile ? 0 : 12,
                    background: BASEMAP_BACKGROUND[mode],
                }}
            >
                <BaseMapLayer mode={mode} />
                <BoundsController bbox={bbox} />
                <BoundaryOverlay boundary={boundary} polygon={polygon} bbox={bbox} isDark={isDark} />
                <InvalidateSize />
                <ClickHandler onClick={onMapClick} />
                <RouteBoundsController route={route} compareRoutes={compareRoutes} isMobile={isMobile} insets={insets} />
                <FocusController request={focusRequest} isMobile={isMobile} insets={insets} />

                {route?.geometry && <SingleRoute route={route} casing={casing} />}
                {compareRoutes?.features && (
                    <CompareRoutes compareRoutes={compareRoutes} highlighted={highlightedRoute} casing={casing} />
                )}

                {startPosition && <PointMarker which="start" position={startPosition} onDragEnd={onMarkerDragEnd} />}
                {endPosition && <PointMarker which="end" position={endPosition} onDragEnd={onMarkerDragEnd} />}
            </MapContainer>

            {!isMobile && (
                <ThemeToggleButton sx={{ position: 'absolute', top: 16, right: 16, zIndex: 1000 }} />
            )}
        </Box>
    );
}

export default memo(MapView);
