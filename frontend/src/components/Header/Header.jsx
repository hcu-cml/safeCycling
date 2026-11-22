import React, { memo } from 'react';
import { Box, Typography, Chip, useTheme } from '@mui/material';
import { DirectionsBike } from '@mui/icons-material';
import { getGlassCard } from '../../theme/theme';

function Header({ countryName }) {
    const theme = useTheme();
    const glassCard = getGlassCard(theme.palette.mode);

    return (
        <Box component="header" sx={{ ...glassCard, display: 'flex', alignItems: 'center', gap: 1.5, p: 1.5 }}>
            <DirectionsBike sx={{ fontSize: 28, color: 'primary.main' }} aria-hidden />
            <Box sx={{ flex: 1 }}>
                <Typography variant="h1" sx={{ lineHeight: 1.2 }}>
                    Safe Cycling
                </Typography>
                <Typography variant="body2" color="text.secondary">
                    Route Planner
                </Typography>
            </Box>
            {countryName && (
                <Chip
                    label={countryName.charAt(0).toUpperCase() + countryName.slice(1)}
                    size="small"
                    color="primary"
                    variant="outlined"
                />
            )}
        </Box>
    );
}

export default memo(Header);
