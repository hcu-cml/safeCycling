import React, { memo, useMemo } from 'react';
import { Box, ButtonBase, LinearProgress, Typography, useTheme } from '@mui/material';
import { CompareArrows, Timer, Straighten, Shield } from '@mui/icons-material';
import { getGlassCard } from '../../theme/theme';
import { ROUTE_META, ROUTE_ORDER } from '../../theme/routeColors';
import RouteSwatch from '../common/RouteSwatch';
import ShareBar from '../common/ShareBar';
import SafeDistanceInfo from '../common/SafeDistanceInfo';
import {
    formatDistance, formatDistanceDiff, formatDuration, formatDurationDiff, formatShare, isNum, kmDecimalsFor,
} from '../../utils/format';

/** Sorted compare features plus shared formatting precision. */
export function useCompareSummary(compareRoutes) {
    return useMemo(() => {
        const features = (compareRoutes?.features || [])
            .filter((f) => ROUTE_META[f.properties?.label])
            .sort((a, b) => ROUTE_ORDER.indexOf(a.properties.label) - ROUTE_ORDER.indexOf(b.properties.label));
        const baseline = features.find((f) => f.properties.label === 'fastest') || features[0] || null;
        const decimals = kmDecimalsFor(...features.map((f) => f.properties.total_length_m));
        return { features, baseline, decimals };
    }, [compareRoutes]);
}

const visuallyHidden = {
    position: 'absolute', width: 1, height: 1, overflow: 'hidden', clip: 'rect(0 0 0 0)', whiteSpace: 'nowrap',
};

function Metric({ icon, value, diff, srLabel }) {
    return (
        <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5 }}>
            {icon}
            <Typography variant="body2" sx={{ fontWeight: 600, fontVariantNumeric: 'tabular-nums' }}>
                <Box component="span" sx={visuallyHidden}>{srLabel}: </Box>
                {value}
            </Typography>
            {diff && (
                <Typography variant="body2" color="text.secondary" sx={{ fontSize: '0.72rem', fontVariantNumeric: 'tabular-nums' }}>
                    ({diff})
                </Typography>
            )}
        </Box>
    );
}

function CompareCard({ feature, baseline, decimals, highlighted, onSelect }) {
    const theme = useTheme();
    const isDark = theme.palette.mode === 'dark';
    const label = feature.properties.label;
    const meta = ROUTE_META[label];
    const p = feature.properties;
    const isBaseline = feature === baseline;
    const selected = highlighted === label;
    const dimmed = highlighted && !selected;

    let timeDiff = null;
    let distDiff = null;
    if (baseline && !isBaseline) {
        const bp = baseline.properties;
        const dTime = isNum(p.estimated_time_min) && isNum(bp.estimated_time_min)
            ? p.estimated_time_min - bp.estimated_time_min : null;
        const dDist = isNum(p.total_length_m) && isNum(bp.total_length_m)
            ? p.total_length_m - bp.total_length_m : null;
        timeDiff = dTime == null ? null : (formatDurationDiff(dTime) ?? 'same');
        distDiff = dDist == null ? null : (formatDistanceDiff(dDist, decimals) ?? 'same');
    }
    const share = isNum(p.safe_distance_share) ? p.safe_distance_share : null;

    return (
        <ButtonBase
            onClick={() => onSelect?.(selected ? null : label)}
            aria-pressed={selected}
            focusRipple
            sx={{
                display: 'flex',
                alignItems: 'stretch',
                justifyContent: 'flex-start',
                textAlign: 'left',
                width: '100%',
                gap: 1.25,
                p: 1.25,
                borderRadius: 2,
                border: '1px solid',
                borderColor: selected
                    ? (isDark ? 'rgba(255,255,255,0.7)' : 'rgba(17,24,39,0.7)')
                    : (isDark ? 'rgba(255,255,255,0.12)' : 'rgba(0,0,0,0.1)'),
                boxShadow: selected ? `inset 0 0 0 1px ${isDark ? 'rgba(255,255,255,0.7)' : 'rgba(17,24,39,0.7)'}` : 'none',
                bgcolor: isDark ? 'rgba(255,255,255,0.04)' : 'rgba(255,255,255,0.55)',
                opacity: dimmed ? 0.7 : 1,
                transition: 'opacity 0.2s, border-color 0.2s',
                '&:hover': { bgcolor: isDark ? 'rgba(255,255,255,0.08)' : 'rgba(255,255,255,0.85)' },
            }}
        >
            <Box sx={{ flex: 1, minWidth: 0, display: 'flex', flexDirection: 'column', gap: 0.5 }}>
                <Box sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
                    <RouteSwatch color={meta.color} dashed={meta.dashed} width={28} />
                    <Typography variant="body1" sx={{ fontWeight: 600 }}>{meta.label}</Typography>
                    <Typography variant="body2" color="text.secondary">{meta.desc}</Typography>
                </Box>

                <Box sx={{ display: 'flex', flexWrap: 'wrap', columnGap: 2, rowGap: 0.25, mt: 0.25 }}>
                    <Metric
                        icon={<Timer sx={{ fontSize: 16, color: 'text.secondary' }} aria-hidden />}
                        value={formatDuration(p.estimated_time_min)}
                        diff={timeDiff}
                        srLabel="Time"
                    />
                    <Metric
                        icon={<Straighten sx={{ fontSize: 16, color: 'text.secondary' }} aria-hidden />}
                        value={formatDistance(p.total_length_m, decimals)}
                        diff={distDiff}
                        srLabel="Distance"
                    />
                    <Metric
                        icon={<Shield sx={{ fontSize: 16, color: 'text.secondary' }} aria-hidden />}
                        value={`${formatShare(share)}${share == null ? '' : ' safe'}`}
                        srLabel="Safe distance"
                    />
                </Box>
                {share != null && <Box sx={{ mt: 0.25 }}><ShareBar share={share} height={4} /></Box>}
            </Box>
        </ButtonBase>
    );
}

function RouteComparisonPanel({ compareRoutes, loading, highlighted, onHighlight, bare = false }) {
    const theme = useTheme();
    const card = bare ? {} : getGlassCard(theme.palette.mode);
    const { features, baseline, decimals } = useCompareSummary(compareRoutes);

    if (features.length === 0) {
        if (!loading) return null;
        return (
            <Box sx={card}>
                <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1 }}>
                    <CompareArrows sx={{ fontSize: 20, color: 'primary.main' }} aria-hidden />
                    <Typography variant="h2">Route Comparison</Typography>
                </Box>
                <LinearProgress color="primary" aria-label="Comparing routes" />
            </Box>
        );
    }

    return (
        <Box sx={{ ...card, position: 'relative', overflow: 'hidden' }} aria-busy={loading || undefined}>
            {loading && (
                <LinearProgress aria-label="Updating comparison" sx={{ position: 'absolute', top: 0, left: 0, right: 0, height: 3 }} />
            )}
            <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 0.5 }}>
                <CompareArrows sx={{ fontSize: 20, color: 'primary.main' }} aria-hidden />
                <Typography variant="h2" sx={{ flex: 1 }}>Route Comparison</Typography>
                <SafeDistanceInfo />
            </Box>
            <Typography variant="body2" color="text.secondary" sx={{ mb: 1.25 }}>
                Differences are relative to the fastest route. Select a route to highlight it.
            </Typography>

            <Box sx={{ display: 'flex', flexDirection: 'column', gap: 1 }}>
                {features.map((feature) => (
                    <CompareCard
                        key={feature.properties.label}
                        feature={feature}
                        baseline={baseline}
                        decimals={decimals}
                        highlighted={highlighted}
                        onSelect={onHighlight}
                    />
                ))}
            </Box>
        </Box>
    );
}

export default memo(RouteComparisonPanel);
