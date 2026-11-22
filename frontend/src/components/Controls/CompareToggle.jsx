import React from 'react';
import { Box, FormControlLabel, Switch } from '@mui/material';
import { CompareArrows } from '@mui/icons-material';

export default function CompareToggle({ checked, onChange, compact = false }) {
    return (
        <FormControlLabel
            control={(
                <Switch
                    checked={checked}
                    onChange={(e) => onChange(e.target.checked)}
                    color="primary"
                    size={compact ? 'small' : 'medium'}
                />
            )}
            label={(
                <Box component="span" sx={{ display: 'inline-flex', alignItems: 'center', gap: 0.5 }}>
                    <CompareArrows sx={{ fontSize: compact ? 16 : 18 }} aria-hidden />
                    <Box component="span" sx={{ fontSize: compact ? '0.75rem' : '0.85rem', whiteSpace: 'nowrap' }}>
                        {compact ? 'Compare' : 'Compare routes'}
                    </Box>
                </Box>
            )}
            sx={{ m: 0, minHeight: 40 }}
        />
    );
}
