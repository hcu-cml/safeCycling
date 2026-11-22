import React from 'react';
import { Box, useTheme } from '@mui/material';
import { ROUTE_CASING } from '../../theme/routeColors';

/**
 * Small line sample matching how a route is drawn on the map (colour over a
 * casing; dashed for the fastest route), so colour is never the only cue.
 */
export default function RouteSwatch({ color, dashed = false, width = 22 }) {
    const theme = useTheme();
    const casing = theme.palette.mode === 'dark' ? ROUTE_CASING.dark : ROUTE_CASING.light;
    const fill = dashed
        ? `repeating-linear-gradient(90deg, ${color} 0 6px, ${casing} 6px 10px)`
        : color;

    return (
        <Box
            aria-hidden
            sx={{
                width,
                height: 8,
                flexShrink: 0,
                borderRadius: 4,
                border: `2px solid ${casing}`,
                background: fill,
            }}
        />
    );
}
