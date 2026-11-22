import React from 'react';
import { IconButton, Tooltip } from '@mui/material';
import { InfoOutlined } from '@mui/icons-material';

// Mirrors SafeCyclingRouteStats (GraphHopper plugin): length of the route
// whose effective risk score — street section or crossing — is at or below
// SAFE_THRESHOLD (0.4), divided by total route length.
export const SAFE_DISTANCE_EXPLANATION = (
    "Share of the route's length that the safety model rates as low-risk: "
    + 'street and crossing sections with a risk score of 0.4 or lower '
    + '(on a 0–1 scale where higher means riskier). '
    + 'It is a model estimate, not a guarantee of safety.'
);

export default function SafeDistanceInfo() {
    return (
        <Tooltip
            title={SAFE_DISTANCE_EXPLANATION}
            describeChild
            enterTouchDelay={0}
            leaveTouchDelay={8000}
            arrow
        >
            <IconButton
                size="small"
                aria-label="About safe distance"
                sx={{ p: 0.5, ml: -0.25, color: 'text.secondary' }}
            >
                <InfoOutlined sx={{ fontSize: 16 }} />
            </IconButton>
        </Tooltip>
    );
}
