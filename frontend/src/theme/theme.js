import { createTheme } from '@mui/material/styles';

const FONT_STACK = [
    '"Inter Variable"',
    'Inter',
    'system-ui',
    '-apple-system',
    '"Segoe UI"',
    'Roboto',
    'Helvetica',
    'Arial',
    'sans-serif',
].join(', ');

export const getTheme = (mode) => createTheme({
    palette: {
        mode,
        primary: {
            main: mode === 'dark' ? '#4caf50' : '#2e7d32',
            light: mode === 'dark' ? '#81c784' : '#4caf50',
            dark: mode === 'dark' ? '#388e3c' : '#1b5e20',
        },
        secondary: {
            main: mode === 'dark' ? '#81c784' : '#2e7d32',
        },
        background: {
            default: mode === 'dark' ? '#0a1a14' : '#f0fdf4',
            paper: mode === 'dark' ? '#14231c' : '#ffffff',
        },
        text: {
            primary: mode === 'dark' ? '#ffffff' : '#111827',
            secondary: mode === 'dark' ? 'rgba(255, 255, 255, 0.72)' : 'rgba(0, 0, 0, 0.64)',
        },
    },
    typography: {
        fontFamily: FONT_STACK,
        h1: { fontSize: '1.6rem', fontWeight: 700 },
        h2: { fontSize: '1.15rem', fontWeight: 600 },
        h3: { fontSize: '0.95rem', fontWeight: 500 },
        body1: { fontSize: '0.875rem' },
        body2: { fontSize: '0.8rem' },
    },
    shape: { borderRadius: 12 },
    components: {
        MuiCssBaseline: {
            styleOverrides: {
                body: {
                    background: mode === 'dark'
                        ? 'linear-gradient(135deg, #0a1a14 0%, #1a2a20 50%, #0d2117 100%)'
                        : 'linear-gradient(135deg, #f0fdf4 0%, #dcfce7 50%, #eff6ff 100%)',
                    minHeight: '100vh',
                },
            },
        },
        MuiPaper: {
            styleOverrides: {
                root: { backgroundImage: 'none' },
            },
        },
        MuiButton: {
            styleOverrides: {
                root: { textTransform: 'none', fontWeight: 500 },
            },
        },
        MuiSlider: {
            styleOverrides: {
                root: { color: mode === 'dark' ? '#4caf50' : '#2e7d32' },
            },
        },
        MuiTooltip: {
            styleOverrides: {
                tooltip: { fontSize: '0.75rem', lineHeight: 1.45, maxWidth: 300 },
            },
        },
    },
});

export const getGlassCard = (mode) => ({
    background: mode === 'dark' ? 'rgba(255, 255, 255, 0.06)' : 'rgba(255, 255, 255, 0.6)',
    backdropFilter: mode === 'dark' ? 'blur(20px)' : 'blur(12px)',
    border: mode === 'dark' ? '1px solid rgba(255, 255, 255, 0.10)' : '1px solid rgba(255, 255, 255, 0.4)',
    borderRadius: '12px',
    boxShadow: mode === 'dark'
        ? '0 8px 32px rgba(76, 175, 80, 0.08)'
        : '0 8px 32px rgba(0, 0, 0, 0.05)',
    padding: '16px',
});

/** Round floating map button (theme toggle, reset …), 40 px touch target. */
export const floatingButtonSx = (mode) => ({
    width: 40,
    height: 40,
    bgcolor: mode === 'dark' ? 'rgba(20, 35, 28, 0.85)' : 'rgba(255, 255, 255, 0.92)',
    backdropFilter: 'blur(10px)',
    border: mode === 'dark' ? '1px solid rgba(255, 255, 255, 0.2)' : '1px solid rgba(0, 0, 0, 0.1)',
    boxShadow: '0 4px 12px rgba(0,0,0,0.15)',
    color: mode === 'dark' ? '#fff' : '#111827',
    '&:hover': {
        bgcolor: mode === 'dark' ? 'rgba(30, 50, 40, 0.95)' : '#ffffff',
    },
});
