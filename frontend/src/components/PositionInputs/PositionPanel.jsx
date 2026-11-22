import React, { memo, useMemo, useRef, useState } from 'react';
import {
    Autocomplete, Box, CircularProgress, IconButton, InputAdornment, TextField, Tooltip,
    Typography, useTheme,
} from '@mui/material';
import { Clear, SwapVert, Place } from '@mui/icons-material';
import { getGlassCard } from '../../theme/theme';
import { MARKER_COLORS } from '../../theme/routeColors';
import useGeocoding from '../../hooks/useGeocoding';

/** "A"/"B" badge matching the map markers. */
function PointBadge({ which }) {
    const isStart = which === 'start';
    return (
        <Box
            aria-hidden
            sx={{
                width: 22,
                height: 22,
                borderRadius: '50%',
                display: 'grid',
                placeItems: 'center',
                fontSize: '0.7rem',
                fontWeight: 700,
                flexShrink: 0,
                bgcolor: isStart ? MARKER_COLORS.paper : MARKER_COLORS.ink,
                color: isStart ? MARKER_COLORS.ink : MARKER_COLORS.paper,
                border: `2px solid ${isStart ? MARKER_COLORS.ink : MARKER_COLORS.paper}`,
                boxShadow: '0 0 0 1px rgba(0,0,0,0.25)',
            }}
        >
            {isStart ? 'A' : 'B'}
        </Box>
    );
}

function GeoInput({ which, label, position, onSelect, onClear, boundary }) {
    const theme = useTheme();
    const isDark = theme.palette.mode === 'dark';
    const geo = useGeocoding(boundary);
    const [open, setOpen] = useState(false);
    const highlighted = useRef(null);
    const inputRef = useRef(null);

    const inputValue = position ? position.label : geo.query;
    const value = useMemo(
        () => (position ? { id: `pos-${position.id}`, label: position.label, lat: position.lat, lon: position.lon } : null),
        [position],
    );
    const options = position ? [] : geo.results;
    const canOpen = !position && geo.query.trim().length >= geo.minQueryLength;

    let noOptionsText = 'No results in Germany. Press Enter to search more widely.';
    if (geo.status === 'error') noOptionsText = geo.error;
    else if (geo.fallback) noOptionsText = 'No results in Germany.';

    const clearAll = () => {
        onClear();
        geo.clear();
        setOpen(false);
    };

    const select = (option) => {
        onSelect({ lat: option.lat, lon: option.lon, label: option.label });
        geo.clear();
        setOpen(false);
    };

    return (
        <Autocomplete
            id={`geo-input-${which}`}
            fullWidth
            size="small"
            options={options}
            value={value}
            inputValue={inputValue}
            open={open && canOpen}
            onOpen={() => setOpen(true)}
            onClose={() => {
                highlighted.current = null;
                setOpen(false);
            }}
            filterOptions={(x) => x}
            getOptionLabel={(option) => option?.label ?? ''}
            getOptionKey={(option) => option.id}
            isOptionEqualToValue={(a, b) => a.id === b.id}
            loading={geo.status === 'loading'}
            loadingText="Searching…"
            noOptionsText={noOptionsText}
            forcePopupIcon={false}
            disableClearable
            clearOnEscape
            selectOnFocus
            handleHomeEndKeys={false}
            onHighlightChange={(_, option) => { highlighted.current = option; }}
            onInputChange={(_, text, reason) => {
                // 'reset' fires when MUI syncs the text to the value; the text is derived instead.
                if (reason !== 'input') return;
                if (position) onClear();
                geo.setQuery(text);
                setOpen(true);
            }}
            onChange={(_, option, reason) => {
                if (reason === 'selectOption' && option) select(option);
                else if (reason === 'clear') clearAll();
            }}
            onKeyDown={(event) => {
                // Enter without a highlighted suggestion = explicit search (Nominatim fallback allowed).
                if (event.key !== 'Enter' || event.nativeEvent.isComposing) return;
                if (open && canOpen && highlighted.current) return;
                if (position) return;
                event.defaultMuiPrevented = true;
                event.preventDefault();
                highlighted.current = null;
                geo.submit();
                setOpen(true);
            }}
            renderOption={(props, option) => {
                const { key: _muiKey, ...rest } = props;
                return (
                    <Box component="li" key={option.id} {...rest} sx={{ gap: 1, fontSize: '0.82rem' }}>
                        <Place sx={{ fontSize: 18, color: 'text.secondary', flexShrink: 0 }} aria-hidden />
                        {option.label}
                    </Box>
                );
            }}
            renderInput={(params) => (
                <TextField
                    {...params}
                    label={label}
                    placeholder="Search address or click map"
                    inputRef={inputRef}
                    InputProps={{
                        ...params.InputProps,
                        startAdornment: (
                            <InputAdornment position="start" sx={{ ml: 0.5 }}>
                                <PointBadge which={which} />
                            </InputAdornment>
                        ),
                        endAdornment: (
                            <InputAdornment position="end" sx={{ gap: 0.25 }}>
                                {(geo.status === 'loading' || position?.labelPending) && (
                                    <CircularProgress
                                        size={16}
                                        aria-label={position ? 'Looking up address' : 'Searching'}
                                    />
                                )}
                                {(position || geo.query) && (
                                    <IconButton
                                        aria-label={`Clear ${label.toLowerCase()}`}
                                        onClick={() => {
                                            clearAll();
                                            inputRef.current?.focus();
                                        }}
                                        sx={{ width: 36, height: 36, mr: -0.5 }}
                                    >
                                        <Clear sx={{ fontSize: 18 }} />
                                    </IconButton>
                                )}
                            </InputAdornment>
                        ),
                    }}
                    sx={{
                        '& .MuiOutlinedInput-root': {
                            bgcolor: isDark ? 'rgba(20, 30, 25, 0.88)' : 'rgba(255,255,255,0.92)',
                            backdropFilter: 'blur(12px)',
                            fontSize: '0.85rem',
                            borderRadius: '10px',
                            boxShadow: '0 2px 12px rgba(0,0,0,0.1)',
                            minHeight: 44,
                            pr: '8px !important',
                        },
                        '& .MuiOutlinedInput-notchedOutline': {
                            borderColor: isDark ? 'rgba(255,255,255,0.16)' : 'rgba(0,0,0,0.12)',
                        },
                    }}
                />
            )}
        />
    );
}

function PositionPanel({ startPosition, endPosition, onSelect, onClear, onSwap, boundary, compact = false }) {
    const theme = useTheme();
    const canSwap = Boolean(startPosition || endPosition);

    return (
        <Box
            sx={{
                ...(compact ? { p: 0 } : getGlassCard(theme.palette.mode)),
                display: 'flex',
                flexDirection: 'column',
                gap: compact ? 1 : 1.5,
            }}
        >
            {!compact && <Typography variant="h2">Positions</Typography>}

            <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5 }}>
                <Box sx={{ flex: 1, minWidth: 0, display: 'flex', flexDirection: 'column', gap: compact ? 1 : 1.5 }}>
                    <GeoInput
                        which="start"
                        label="Start location"
                        position={startPosition}
                        onSelect={(place) => onSelect('start', place)}
                        onClear={() => onClear('start')}
                        boundary={boundary}
                    />
                    <GeoInput
                        which="end"
                        label="Destination"
                        position={endPosition}
                        onSelect={(place) => onSelect('end', place)}
                        onClear={() => onClear('end')}
                        boundary={boundary}
                    />
                </Box>
                <Tooltip title="Swap start and destination">
                    <span>
                        <IconButton
                            aria-label="Swap start and destination"
                            onClick={onSwap}
                            disabled={!canSwap}
                            sx={{
                                width: 40,
                                height: 40,
                                ...(compact && {
                                    bgcolor: theme.palette.mode === 'dark' ? 'rgba(20, 30, 25, 0.88)' : 'rgba(255,255,255,0.92)',
                                    boxShadow: '0 2px 12px rgba(0,0,0,0.1)',
                                }),
                            }}
                        >
                            <SwapVert />
                        </IconButton>
                    </span>
                </Tooltip>
            </Box>
        </Box>
    );
}

export default memo(PositionPanel);
