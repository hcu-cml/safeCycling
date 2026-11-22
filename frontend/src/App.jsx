import React, { useState, useCallback, useEffect, useMemo } from 'react';
import {
    Alert, Box, Button, CssBaseline, IconButton, LinearProgress, Snackbar, ThemeProvider, Tooltip,
    useMediaQuery, useTheme,
} from '@mui/material';
import { RestartAlt } from '@mui/icons-material';
import AppLayout from './components/Layout/AppLayout';
import Header from './components/Header/Header';
import PositionPanel from './components/PositionInputs/PositionPanel';
import SafetySlider from './components/SafetySlider/SafetySlider';
import MapView from './components/Map/MapView';
import RouteStatsPanel from './components/RouteStats/RouteStatsPanel';
import RouteComparisonPanel from './components/RouteComparison/RouteComparisonPanel';
import MobileBottomSheet from './components/RouteStats/MobileBottomSheet';
import { SingleRouteSummary, CompareSummary } from './components/RouteStats/RouteSummary';
import CompareToggle from './components/Controls/CompareToggle';
import RouteStatus from './components/Controls/RouteStatus';
import ThemeToggleButton from './components/Controls/ThemeToggleButton';
import useRouting from './hooks/useRouting';
import usePoints from './hooks/usePoints';
import useCountryInfo from './hooks/useCountryInfo';
import useElementHeight from './hooks/useElementHeight';
import { pointInBoundary } from './utils/geometry';
import { sliderToCoeffs } from './utils/priority';
import { getTheme, getGlassCard, floatingButtonSx } from './theme/theme';
import { ColorModeContext, getInitialMode, storeMode } from './theme/ColorModeContext';

const DEFAULT_PRIORITY = 50;

function AppContent() {
    const theme = useTheme();
    const isMobile = useMediaQuery(theme.breakpoints.down('md'), { noSsr: true });
    const isDark = theme.palette.mode === 'dark';

    // ---------- Routing area ----------
    const country = useCountryInfo();
    const boundary = country.data?.boundary ?? null;
    const polygon = country.data?.polygon ?? null;
    const searchBoundary = boundary || polygon;

    // ---------- Inputs ----------
    const { points, placeByClick, movePoint, setPoint, swap, reset: resetPoints } = usePoints();
    const { start, end } = points;
    const [sliderValue, setSliderValue] = useState(DEFAULT_PRIORITY);
    const [committedSlider, setCommittedSlider] = useState(DEFAULT_PRIORITY);
    const [compareMode, setCompareMode] = useState(false);
    const [highlighted, setHighlighted] = useState(null);
    const [focusRequest, setFocusRequest] = useState(null);
    const [notice, setNotice] = useState({ open: false, message: '', severity: 'info', key: 0 });

    const routing = useRouting();
    const { request, retry, cancel, clear: clearRouting } = routing;

    const notify = useCallback((message, severity = 'info') => {
        setNotice({ open: true, message, severity, key: Date.now() });
    }, []);

    /** Accept a point only inside Germany; until the boundary is known, ask the user to wait. */
    const validatePoint = useCallback(({ lat, lon }) => {
        if (country.status === 'loading') {
            notify('Still loading the routing area — please try again in a moment.');
            return false;
        }
        if (country.status === 'ready' && !pointInBoundary(lat, lon, boundary, polygon)) {
            notify('Routing is available within Germany only.', 'warning');
            return false;
        }
        // If the area failed to load, the server validates (outside_area).
        return true;
    }, [country.status, boundary, polygon, notify]);

    const handleMapClick = useCallback((pos) => {
        if (validatePoint(pos)) placeByClick(pos);
    }, [validatePoint, placeByClick]);

    const handleMarkerDragEnd = useCallback((which, pos) => {
        if (!validatePoint(pos)) return false;
        movePoint(which, pos);
        return true;
    }, [validatePoint, movePoint]);

    const handleSelectPlace = useCallback((which, place) => {
        setPoint(which, place);
        const other = which === 'start' ? end : start;
        setFocusRequest({ points: other ? [place, other] : [place] });
    }, [setPoint, start, end]);

    const handleClearPlace = useCallback((which) => setPoint(which, null), [setPoint]);

    const handleCompareChange = useCallback((checked) => {
        setCompareMode(checked);
        setHighlighted(null);
    }, []);

    const handleReset = useCallback(() => {
        resetPoints();
        setSliderValue(DEFAULT_PRIORITY);
        setCommittedSlider(DEFAULT_PRIORITY);
        setCompareMode(false);
        setHighlighted(null);
        setFocusRequest(null);
        clearRouting();
    }, [resetPoints, clearRouting]);

    // ---------- Automatic (re)calculation ----------
    // Endpoint identity by coordinates only: label lookups don't re-route.
    const startKey = start ? `${start.lat},${start.lon}` : '';
    const endKey = end ? `${end.lat},${end.lon}` : '';
    const endpoints = useMemo(() => (start && end
        ? { start: { lat: start.lat, lon: start.lon }, end: { lat: end.lat, lon: end.lon } }
        : null
    ), [startKey, endKey]); // eslint-disable-line react-hooks/exhaustive-deps

    // Results for other endpoints are stale — drop them (and cancel requests).
    useEffect(() => {
        clearRouting();
        setHighlighted(null);
    }, [startKey, endKey, clearRouting]);

    useEffect(() => {
        if (!endpoints) {
            cancel();
            return;
        }
        if (compareMode) {
            request({ ...endpoints, compare: true });
        } else {
            request({ ...endpoints, compare: false, ...sliderToCoeffs(committedSlider) });
        }
    }, [endpoints, compareMode, committedSlider, request, cancel]);

    // ---------- Derived view state ----------
    const route = compareMode ? null : routing.route;
    const compareRoutes = compareMode ? routing.compareRoutes : null;
    const routeProps = route?.properties ?? null;
    const hasResult = Boolean(routeProps || compareRoutes?.features?.length);
    const canReset = Boolean(start || end || compareMode || sliderValue !== DEFAULT_PRIORITY || routing.error);

    const [overlayRef, overlayHeight] = useElementHeight();
    const [sheetHeight, setSheetHeight] = useState(0);
    const insets = useMemo(() => ({ top: overlayHeight, bottom: sheetHeight }), [overlayHeight, sheetHeight]);

    const status = (
        <RouteStatus
            hasStart={Boolean(start)}
            hasEnd={Boolean(end)}
            loading={routing.loading}
            error={routing.error}
            compareMode={compareMode}
            onRetry={retry}
            isMobile={isMobile}
        />
    );

    const countryAlert = country.status === 'error' && (
        <Alert
            severity="error"
            action={<Button color="inherit" size="small" onClick={country.retry}>Retry</Button>}
        >
            {country.error}
        </Alert>
    );

    const resultsPanel = compareMode ? (
        <RouteComparisonPanel
            compareRoutes={compareRoutes}
            loading={routing.loading}
            highlighted={highlighted}
            onHighlight={setHighlighted}
            bare={isMobile}
        />
    ) : (
        <RouteStatsPanel properties={routeProps} loading={routing.loading} bare={isMobile} />
    );

    const positionPanel = (
        <PositionPanel
            startPosition={start}
            endPosition={end}
            onSelect={handleSelectPlace}
            onClear={handleClearPlace}
            onSwap={swap}
            boundary={searchBoundary}
            compact={isMobile}
        />
    );

    const slider = (
        <SafetySlider
            value={sliderValue}
            onChange={setSliderValue}
            onChangeCommitted={setCommittedSlider}
            disabled={compareMode}
            compact={isMobile}
        />
    );

    // ---------- Desktop sidebar ----------
    const sidebar = !isMobile && (
        <>
            <Header countryName={country.data?.country ?? country.data?.name} />
            {countryAlert}
            {positionPanel}
            {slider}
            <Box sx={{ ...getGlassCard(theme.palette.mode), p: 1.5, display: 'flex', flexDirection: 'column', gap: 1 }}>
                <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 1 }}>
                    <CompareToggle checked={compareMode} onChange={handleCompareChange} />
                    <Button
                        variant="outlined"
                        color="secondary"
                        startIcon={<RestartAlt />}
                        onClick={handleReset}
                        disabled={!canReset}
                        sx={{ minHeight: 40 }}
                    >
                        Reset
                    </Button>
                </Box>
                {status}
            </Box>
            {resultsPanel}
        </>
    );

    // ---------- Mobile bottom sheet ----------
    let sheetSummary = null;
    if (routing.error || !hasResult) {
        sheetSummary = status;
    } else {
        sheetSummary = (
            <>
                {routing.loading && <LinearProgress aria-label="Updating route" sx={{ height: 2, mb: 1, borderRadius: 1 }} />}
                {compareMode
                    ? <CompareSummary compareRoutes={compareRoutes} />
                    : <SingleRouteSummary properties={routeProps} />}
            </>
        );
    }

    return (
        <>
            <AppLayout sidebar={sidebar}>
                <Box sx={{ flex: 1, position: 'relative', minHeight: 0 }}>
                    <MapView
                        bbox={country.data?.bbox}
                        polygon={polygon}
                        boundary={boundary}
                        startPosition={start}
                        endPosition={end}
                        route={route}
                        compareRoutes={compareRoutes}
                        highlightedRoute={highlighted}
                        focusRequest={focusRequest}
                        onMapClick={handleMapClick}
                        onMarkerDragEnd={handleMarkerDragEnd}
                        isMobile={isMobile}
                        insets={isMobile ? insets : undefined}
                    />
                </Box>
            </AppLayout>

            {isMobile && (
                <>
                    {/* Top controls overlaid on the map */}
                    <Box
                        ref={overlayRef}
                        sx={{
                            position: 'fixed',
                            top: 0,
                            left: 0,
                            right: 0,
                            zIndex: 1100,
                            pt: 'calc(env(safe-area-inset-top, 0px) + 14px)',
                            pl: 'calc(env(safe-area-inset-left, 0px) + 8px)',
                            pr: 'calc(env(safe-area-inset-right, 0px) + 8px)',
                            pb: 1.5,
                            display: 'flex',
                            flexDirection: 'column',
                            gap: 1,
                            background: isDark
                                ? 'linear-gradient(to bottom, rgba(10, 26, 20, 0.8) 0%, rgba(10, 26, 20, 0.5) 80%, transparent 100%)'
                                : 'linear-gradient(to bottom, rgba(255,255,255,0.8) 0%, rgba(255,255,255,0.45) 80%, transparent 100%)',
                            pointerEvents: 'none',
                            '& > *': { pointerEvents: 'auto' },
                        }}
                    >
                        {positionPanel}
                        <Box sx={{ display: 'flex', alignItems: 'flex-start', gap: 1, px: 0.5 }}>
                            <Box sx={{ flex: 1, minWidth: 0 }}>{slider}</Box>
                            <Box
                                sx={{
                                    px: 1,
                                    borderRadius: 2,
                                    bgcolor: isDark ? 'rgba(15, 25, 20, 0.85)' : 'rgba(255, 255, 255, 0.9)',
                                    boxShadow: '0 2px 8px rgba(0,0,0,0.12)',
                                }}
                            >
                                <CompareToggle checked={compareMode} onChange={handleCompareChange} compact />
                            </Box>
                        </Box>
                        {countryAlert}
                    </Box>

                    <MobileBottomSheet
                        summary={sheetSummary}
                        onHeightChange={setSheetHeight}
                        floatingActions={(
                            <>
                                <ThemeToggleButton />
                                {canReset && (
                                    <Tooltip title="Reset">
                                        <IconButton
                                            aria-label="Reset route planner"
                                            onClick={handleReset}
                                            sx={floatingButtonSx(theme.palette.mode)}
                                        >
                                            <RestartAlt fontSize="small" />
                                        </IconButton>
                                    </Tooltip>
                                )}
                            </>
                        )}
                    >
                        {hasResult && !routing.error ? resultsPanel : null}
                    </MobileBottomSheet>
                </>
            )}

            <Snackbar
                key={notice.key}
                open={notice.open}
                autoHideDuration={4000}
                onClose={(_, reason) => {
                    if (reason !== 'clickaway') setNotice((n) => ({ ...n, open: false }));
                }}
                anchorOrigin={{ vertical: 'bottom', horizontal: 'center' }}
                sx={isMobile ? { bottom: sheetHeight + 16 } : undefined}
            >
                <Alert
                    severity={notice.severity}
                    variant="filled"
                    onClose={() => setNotice((n) => ({ ...n, open: false }))}
                    sx={{ width: '100%' }}
                >
                    {notice.message}
                </Alert>
            </Snackbar>
        </>
    );
}

function App() {
    const [mode, setMode] = useState(getInitialMode);

    const colorMode = useMemo(() => ({
        mode,
        toggleMode: () => {
            const next = mode === 'dark' ? 'light' : 'dark';
            storeMode(next);
            setMode(next);
        },
    }), [mode]);

    const theme = useMemo(() => getTheme(mode), [mode]);

    return (
        <ColorModeContext.Provider value={colorMode}>
            <ThemeProvider theme={theme}>
                <CssBaseline enableColorScheme />
                <AppContent />
            </ThemeProvider>
        </ColorModeContext.Provider>
    );
}

export default App;
