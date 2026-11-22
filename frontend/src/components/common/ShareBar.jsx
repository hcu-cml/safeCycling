import React from 'react';
import { Box, useTheme } from '@mui/material';
import { getPriorityColor } from '../../theme/routeColors';
import { isNum } from '../../utils/format';

/** Thin bar for a 0–1 share, coloured on the RdYlBu scale (red = low, blue = high). */
export default function ShareBar({ share, height = 6 }) {
    const theme = useTheme();
    if (!isNum(share)) return null;
    const pct = Math.min(100, Math.max(0, share * 100));

    return (
        <Box
            aria-hidden
            sx={{
                height,
                borderRadius: height / 2,
                overflow: 'hidden',
                bgcolor: theme.palette.mode === 'dark' ? 'rgba(255,255,255,0.1)' : 'rgba(0,0,0,0.08)',
            }}
        >
            <Box sx={{ width: `${pct}%`, height: '100%', bgcolor: getPriorityColor(pct), borderRadius: height / 2 }} />
        </Box>
    );
}
