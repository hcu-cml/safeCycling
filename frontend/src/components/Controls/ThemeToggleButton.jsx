import React from 'react';
import { IconButton, Tooltip, useTheme } from '@mui/material';
import { LightMode, DarkMode } from '@mui/icons-material';
import { useColorMode } from '../../theme/ColorModeContext';
import { floatingButtonSx } from '../../theme/theme';

export default function ThemeToggleButton({ sx }) {
    const theme = useTheme();
    const { toggleMode } = useColorMode();
    const isDark = theme.palette.mode === 'dark';
    const label = isDark ? 'Switch to light mode' : 'Switch to dark mode';

    return (
        <Tooltip title={label}>
            <IconButton
                onClick={toggleMode}
                aria-label={label}
                sx={[floatingButtonSx(theme.palette.mode), ...(Array.isArray(sx) ? sx : [sx])]}
            >
                {isDark ? <LightMode fontSize="small" /> : <DarkMode fontSize="small" />}
            </IconButton>
        </Tooltip>
    );
}
