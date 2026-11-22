import React, { memo } from 'react';
import { Box, Typography, Slider, useTheme } from '@mui/material';
import { Speed, Balance, Shield, CompareArrows } from '@mui/icons-material';
import { getGlassCard } from '../../theme/theme';
import { getPriorityColor, PRIORITY_GRADIENT } from '../../theme/routeColors';
import { priorityDescription, priorityLabel, sliderToCoeffs } from '../../utils/priority';

// Kept for existing imports; the mapping lives in utils/priority.js.
export { sliderToCoeffs };

const marks = [
    { value: 0, label: 'Fastest' },
    { value: 50, label: 'Balanced' },
    { value: 100, label: 'Safest' },
];

const COMPARE_HINT = 'Compare shows all three priorities.';

function ariaValueText(value) {
    return `${priorityLabel(value)} (${value} of 100, from fastest to safest)`;
}

function PriorityIcon({ value, color }) {
    const sx = { color };
    if (value < 25) return <Speed sx={sx} aria-hidden />;
    if (value < 75) return <Balance sx={sx} aria-hidden />;
    return <Shield sx={sx} aria-hidden />;
}

/**
 * Safety-vs-speed slider. `onChange` fires while dragging (visual only);
 * `onChangeCommitted` fires on release / key press and drives routing.
 */
function SafetySlider({ value, onChange, onChangeCommitted, disabled = false, compact = false }) {
    const theme = useTheme();
    const isDark = theme.palette.mode === 'dark';
    const priorityColor = disabled ? theme.palette.action.disabled : getPriorityColor(value);
    const hintId = compact ? 'priority-hint-compact' : 'priority-hint';

    const slider = (
        <Slider
            value={value}
            onChange={(_, v) => onChange(v)}
            onChangeCommitted={(_, v) => onChangeCommitted?.(v)}
            min={0}
            max={100}
            step={1}
            marks={marks}
            disabled={disabled}
            aria-label="Route priority, from fastest to safest"
            aria-describedby={hintId}
            getAriaValueText={ariaValueText}
            sx={{
                mx: 1,
                width: 'calc(100% - 16px)',
                // Show the full five-colour scale; MUI's track only covers up to the thumb.
                '& .MuiSlider-track': {
                    background: 'transparent',
                    border: 'none',
                },
                '& .MuiSlider-rail': {
                    opacity: disabled ? 0.35 : 1,
                    height: 6,
                    background: PRIORITY_GRADIENT,
                },
                '& .MuiSlider-thumb': {
                    width: 22,
                    height: 22,
                    bgcolor: priorityColor,
                    border: `2px solid ${isDark ? '#0f172a' : '#ffffff'}`,
                    boxShadow: `0 0 0 1px ${isDark ? 'rgba(255,255,255,0.6)' : 'rgba(0,0,0,0.45)'}`,
                    '&:hover, &.Mui-focusVisible': {
                        boxShadow: `0 0 0 6px ${isDark ? 'rgba(255,255,255,0.18)' : 'rgba(0,0,0,0.14)'}`,
                    },
                },
                '& .MuiSlider-mark': {
                    bgcolor: isDark ? 'rgba(255,255,255,0.4)' : 'rgba(0,0,0,0.35)',
                },
                '& .MuiSlider-markLabel': {
                    color: 'text.secondary',
                    fontSize: '0.72rem',
                    fontWeight: 500,
                    ...(compact && {
                        // Readable over the map on mobile.
                        color: 'text.primary',
                        px: 0.75,
                        borderRadius: 1,
                        lineHeight: 1.5,
                        bgcolor: isDark ? 'rgba(15, 25, 20, 0.85)' : 'rgba(255, 255, 255, 0.9)',
                    }),
                },
                '& .MuiSlider-markLabel[data-index="0"]': {
                    transform: 'translateX(0)',
                },
                '& .MuiSlider-markLabel[data-index="2"]': {
                    transform: 'translateX(-100%)',
                },
            }}
        />
    );

    if (compact) {
        return (
            <Box>
                {slider}
                <Typography
                    id={hintId}
                    variant="caption"
                    sx={disabled ? {
                        display: 'block',
                        mt: 0.5,
                        px: 0.75,
                        width: 'fit-content',
                        borderRadius: 1,
                        color: 'text.primary',
                        bgcolor: isDark ? 'rgba(15, 25, 20, 0.85)' : 'rgba(255, 255, 255, 0.9)',
                    } : { position: 'absolute', width: 1, height: 1, overflow: 'hidden', clip: 'rect(0 0 0 0)' }}
                >
                    {disabled ? COMPARE_HINT : priorityDescription(value)}
                </Typography>
            </Box>
        );
    }

    return (
        <Box sx={{ ...getGlassCard(theme.palette.mode) }}>
            <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1 }}>
                {disabled
                    ? <CompareArrows sx={{ color: 'text.secondary' }} aria-hidden />
                    : <PriorityIcon value={value} color={priorityColor} />}
                <Typography variant="h2" sx={{ flex: 1 }}>Route Priority</Typography>
                {!disabled && (
                    <Typography variant="body2" sx={{ fontWeight: 600 }}>{priorityLabel(value)}</Typography>
                )}
            </Box>

            {slider}

            <Typography id={hintId} variant="body2" color="text.secondary" sx={{ mt: 0.5 }}>
                {disabled ? COMPARE_HINT : priorityDescription(value)}
            </Typography>
        </Box>
    );
}

export default memo(SafetySlider);
