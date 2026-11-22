import React from 'react';
import { Box, Typography } from '@mui/material';
import { Straighten, Timer, Shield } from '@mui/icons-material';
import RouteSwatch from '../common/RouteSwatch';
import { ROUTE_META, getPriorityColor } from '../../theme/routeColors';
import { useCompareSummary } from '../RouteComparison/RouteComparisonPanel';
import { coeffsToSlider } from '../../utils/priority';
import { formatDistance, formatDuration, formatShare } from '../../utils/format';

function Item({ icon, children }) {
    return (
        <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5, minWidth: 0 }}>
            {icon}
            <Typography variant="body2" sx={{ fontWeight: 600, whiteSpace: 'nowrap', fontVariantNumeric: 'tabular-nums' }}>
                {children}
            </Typography>
        </Box>
    );
}

/** One-line summary of a single route (collapsed mobile sheet). */
export function SingleRouteSummary({ properties: p }) {
    const value = coeffsToSlider(p.x, p.y);
    return (
        <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-around', gap: 1 }}>
            {value != null && <RouteSwatch color={getPriorityColor(value)} />}
            <Item icon={<Straighten sx={{ fontSize: 16, color: 'text.secondary' }} aria-hidden />}>
                {formatDistance(p.total_length_m)}
            </Item>
            <Item icon={<Timer sx={{ fontSize: 16, color: 'text.secondary' }} aria-hidden />}>
                {formatDuration(p.estimated_time_min)}
            </Item>
            <Item icon={<Shield sx={{ fontSize: 16, color: 'text.secondary' }} aria-hidden />}>
                {formatShare(p.safe_distance_share)} safe
            </Item>
        </Box>
    );
}

/** Three-column summary of a comparison (collapsed mobile sheet). */
export function CompareSummary({ compareRoutes }) {
    const { features, decimals } = useCompareSummary(compareRoutes);
    return (
        <Box sx={{ display: 'grid', gridTemplateColumns: `repeat(${features.length || 1}, 1fr)`, gap: 1 }}>
            {features.map((f) => {
                const meta = ROUTE_META[f.properties.label];
                return (
                    <Box key={f.properties.label} sx={{ minWidth: 0 }}>
                        <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5 }}>
                            <RouteSwatch color={meta.color} dashed={meta.dashed} width={18} />
                            <Typography variant="caption" sx={{ fontWeight: 600 }}>{meta.label}</Typography>
                        </Box>
                        <Typography variant="body2" sx={{ fontWeight: 600, fontVariantNumeric: 'tabular-nums' }}>
                            {formatDuration(f.properties.estimated_time_min)}
                        </Typography>
                        <Typography variant="caption" color="text.secondary" sx={{ fontVariantNumeric: 'tabular-nums' }}>
                            {formatDistance(f.properties.total_length_m, decimals)} · {formatShare(f.properties.safe_distance_share)} safe
                        </Typography>
                    </Box>
                );
            })}
        </Box>
    );
}
