import React from 'react';
import { Box } from '@mui/material';

/**
 * Responsive layout: sidebar (controls) + main (map) on desktop.
 * On mobile only the map is rendered here; App.jsx overlays the controls.
 */
export default function AppLayout({ sidebar, children }) {
    return (
        <Box
            sx={{
                display: 'grid',
                gridTemplateColumns: { xs: '1fr', md: '380px 1fr' },
                height: '100%',
                gap: { xs: 0, md: 1.5 },
                p: { xs: 0, md: 1.5 },
                overflow: 'hidden',
                position: 'relative',
            }}
        >
            {sidebar && (
                <Box
                    component="aside"
                    aria-label="Route planner controls"
                    sx={{
                        display: { xs: 'none', md: 'flex' },
                        flexDirection: 'column',
                        gap: 1,
                        minHeight: 0,
                        overflowY: 'auto',
                        overflowX: 'hidden',
                        pr: 0.5,
                    }}
                >
                    {sidebar}
                </Box>
            )}
            <Box
                component="main"
                sx={{ display: 'flex', flexDirection: 'column', minHeight: 0, overflow: 'hidden', position: 'relative' }}
            >
                {children}
            </Box>
        </Box>
    );
}
