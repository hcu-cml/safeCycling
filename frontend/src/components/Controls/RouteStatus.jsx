import React from 'react';
import { Alert, Box, Button, CircularProgress, Typography } from '@mui/material';
import { TouchApp } from '@mui/icons-material';

/**
 * One line telling the user what happens next: a hint, a progress note, or
 * an error with a Retry button. Announced politely to screen readers.
 */
export default function RouteStatus({
    hasStart,
    hasEnd,
    loading,
    error,
    compareMode,
    onRetry,
    isMobile = false,
    sx,
}) {
    if (error) {
        return (
            <Alert
                severity="error"
                role="alert"
                sx={{ alignItems: 'center', ...sx }}
                action={onRetry ? (
                    <Button color="inherit" size="small" onClick={onRetry} sx={{ minHeight: 36 }}>
                        Retry
                    </Button>
                ) : null}
            >
                {error}
            </Alert>
        );
    }

    let content = null;
    if (loading) {
        content = (
            <>
                <CircularProgress size={14} thickness={5} aria-hidden />
                <span>{compareMode ? 'Comparing routes…' : 'Calculating route…'}</span>
            </>
        );
    } else if (!hasStart || !hasEnd) {
        const action = isMobile ? 'Tap' : 'Click';
        content = (
            <>
                <TouchApp sx={{ fontSize: 16 }} aria-hidden />
                <span>
                    {!hasStart
                        ? `${action} the map or search to set a start point.`
                        : `Now set a destination — ${action.toLowerCase()} the map or search.`}
                </span>
            </>
        );
    }

    // The live region stays mounted (even when empty) so updates are announced.
    return (
        <Box role="status" aria-live="polite" sx={sx}>
            {content && (
                <Typography
                    variant="body2"
                    color="text.secondary"
                    component="div"
                    sx={{ display: 'flex', alignItems: 'center', gap: 0.75 }}
                >
                    {content}
                </Typography>
            )}
        </Box>
    );
}
