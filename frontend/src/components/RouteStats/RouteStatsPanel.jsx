import React, { memo, useId, useState } from 'react';
import { Box, Button, Collapse, LinearProgress, Typography, useTheme } from '@mui/material';
import { Straighten, Shield, Timer, ExpandMore } from '@mui/icons-material';
import { getGlassCard } from '../../theme/theme';
import { getPriorityColor } from '../../theme/routeColors';
import RouteSwatch from '../common/RouteSwatch';
import ShareBar from '../common/ShareBar';
import SafeDistanceInfo from '../common/SafeDistanceInfo';
import { coeffsToSlider, priorityLabel } from '../../utils/priority';
import {
    formatDistance, formatDuration, formatInteger, formatNumber, formatShare, isNum,
} from '../../utils/format';

function StatRow({ icon, label, value, extra }) {
    return (
        <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, minHeight: 28 }}>
            {icon}
            <Typography variant="body2" color="text.secondary" component="div" sx={{ flex: 1, display: 'flex', alignItems: 'center' }}>
                {label}
                {extra}
            </Typography>
            <Typography variant="body2" sx={{ fontWeight: 600, fontVariantNumeric: 'tabular-nums' }}>
                {value}
            </Typography>
        </Box>
    );
}

function DetailRow({ label, value }) {
    return (
        <Box sx={{ display: 'flex', justifyContent: 'space-between', gap: 2 }}>
            <Typography variant="body2" color="text.secondary">{label}</Typography>
            <Typography variant="body2" sx={{ fontWeight: 500, fontVariantNumeric: 'tabular-nums' }}>{value}</Typography>
        </Box>
    );
}

/** Collapsed "Details" section with the model metrics and coefficients. */
function RouteDetails({ properties: p }) {
    const [open, setOpen] = useState(false);
    const id = useId();
    const showEffective = isNum(p.effective_x) && isNum(p.effective_y)
        && (p.effective_x !== p.x || p.effective_y !== p.y);

    return (
        <Box>
            <Button
                size="small"
                onClick={() => setOpen((v) => !v)}
                aria-expanded={open}
                aria-controls={id}
                endIcon={<ExpandMore sx={{ transform: open ? 'rotate(180deg)' : 'none', transition: 'transform 0.2s' }} />}
                sx={{ px: 1, ml: -1, minHeight: 36, color: 'text.secondary' }}
            >
                Details
            </Button>
            <Collapse in={open} id={id}>
                <Box sx={{ display: 'flex', flexDirection: 'column', gap: 0.5, pt: 0.5 }}>
                    <DetailRow label="Segments traversed" value={formatInteger(p.num_segments)} />
                    <DetailRow label="Sum of adjusted scores" value={formatNumber(p.sum_adjusted_score, 2)} />
                    <DetailRow label="Risk exposure (length-weighted)" value={formatNumber(p.exposure_length_weighted, 1)} />
                    <DetailRow label="Avg score per segment" value={formatNumber(p.mean_score_per_segment, 4)} />
                    <DetailRow label="Avg score per meter" value={formatNumber(p.mean_score_per_meter, 4)} />
                    <DetailRow label="Weights (x, y)" value={`${formatNumber(p.x, 2)}, ${formatNumber(p.y, 2)}`} />
                    {showEffective && (
                        <DetailRow
                            label="Effective weights (x, y)"
                            value={`${formatNumber(p.effective_x, 3)}, ${formatNumber(p.effective_y, 3)}`}
                        />
                    )}
                    {p.warning && (
                        <Typography variant="caption" color="text.secondary">Note: {p.warning}</Typography>
                    )}
                </Box>
            </Collapse>
        </Box>
    );
}

function RouteStatsPanel({ properties, loading, bare = false }) {
    const theme = useTheme();
    const card = bare ? {} : getGlassCard(theme.palette.mode);

    if (!properties) {
        if (!loading) return null;
        return (
            <Box sx={card}>
                <Typography variant="h2" sx={{ mb: 1 }}>Route</Typography>
                <LinearProgress color="primary" aria-label="Calculating route" />
            </Box>
        );
    }

    const p = properties;
    const sliderValue = coeffsToSlider(p.x, p.y);
    const routeColor = sliderValue == null ? null : getPriorityColor(sliderValue);
    const share = isNum(p.safe_distance_share) ? p.safe_distance_share : null;

    return (
        <Box sx={{ ...card, position: 'relative', overflow: 'hidden' }} aria-busy={loading || undefined}>
            {loading && (
                <LinearProgress
                    aria-label="Updating route"
                    sx={{ position: 'absolute', top: 0, left: 0, right: 0, height: 3 }}
                />
            )}

            <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1.25 }}>
                <Typography variant="h2" sx={{ flex: 1 }}>Route</Typography>
                {routeColor && (
                    <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.75 }}>
                        <RouteSwatch color={routeColor} />
                        <Typography variant="body2" sx={{ fontWeight: 600 }}>{priorityLabel(sliderValue)}</Typography>
                    </Box>
                )}
            </Box>

            <Box sx={{ display: 'flex', flexDirection: 'column', gap: 0.5, opacity: loading ? 0.6 : 1, transition: 'opacity 0.2s' }}>
                <StatRow
                    icon={<Straighten sx={{ fontSize: 18, color: 'text.secondary' }} aria-hidden />}
                    label="Distance"
                    value={formatDistance(p.total_length_m)}
                />
                <StatRow
                    icon={<Timer sx={{ fontSize: 18, color: 'text.secondary' }} aria-hidden />}
                    label="Estimated time"
                    value={formatDuration(p.estimated_time_min)}
                />
                <StatRow
                    icon={<Shield sx={{ fontSize: 18, color: 'text.secondary' }} aria-hidden />}
                    label="Safe distance"
                    extra={<SafeDistanceInfo />}
                    value={formatShare(share, 1)}
                />
                {share != null && <ShareBar share={share} />}
                {share == null && p.warning && (
                    <Typography variant="caption" color="text.secondary">
                        Safety statistics aren&apos;t available for this route.
                    </Typography>
                )}
            </Box>

            <Box sx={{ mt: 1 }}>
                <RouteDetails properties={p} />
            </Box>
        </Box>
    );
}

export default memo(RouteStatsPanel);
