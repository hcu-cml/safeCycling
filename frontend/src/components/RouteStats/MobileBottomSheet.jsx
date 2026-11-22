import React, { useState, useRef, useCallback, useEffect, useId } from 'react';
import { Box, useTheme } from '@mui/material';

const DRAG_THRESHOLD = 50;

/**
 * Bottom sheet for mobile. The header (grab handle + collapsed summary) is
 * the drag/tap target; the expanded body scrolls normally.
 *
 *  - `summary`        content shown in the header while collapsed
 *  - `children`       expanded content (omit to make the sheet non-expandable)
 *  - `floatingActions` buttons that float just above the sheet
 *  - `onHeightChange` reports the sheet height so the map can keep
 *                      attribution and fitted routes clear of it
 */
export default function MobileBottomSheet({ summary, children, floatingActions, onHeightChange }) {
    const theme = useTheme();
    const isDark = theme.palette.mode === 'dark';
    const [expanded, setExpanded] = useState(false);
    const sheetRef = useRef(null);
    const dragStart = useRef(null);
    const dragOffset = useRef(0);
    const didDrag = useRef(false);
    const bodyId = useId();

    const canExpand = Boolean(children);
    const isExpanded = expanded && canExpand;
    const hasSheet = Boolean(summary) || canExpand;

    useEffect(() => {
        if (!canExpand) setExpanded(false);
    }, [canExpand]);

    // Report height changes (collapse/expand, content changes).
    useEffect(() => {
        const el = sheetRef.current;
        if (!el || !onHeightChange) return undefined;
        const report = () => onHeightChange(hasSheet ? Math.round(el.getBoundingClientRect().height) : 0);
        report();
        const observer = new ResizeObserver(report);
        observer.observe(el);
        return () => observer.disconnect();
    }, [onHeightChange, hasSheet]);

    const toggle = useCallback(() => {
        if (canExpand) setExpanded((v) => !v);
    }, [canExpand]);

    const handleTouchStart = useCallback((e) => {
        dragStart.current = e.touches[0].clientY;
        dragOffset.current = 0;
        didDrag.current = false;
    }, []);

    const handleTouchMove = useCallback((e) => {
        if (dragStart.current === null || !canExpand) return;
        const dy = e.touches[0].clientY - dragStart.current;
        dragOffset.current = dy;
        if (Math.abs(dy) > 6) didDrag.current = true;
        const clamped = isExpanded ? Math.max(0, dy) : Math.min(0, dy);
        if (sheetRef.current) sheetRef.current.style.transform = `translateY(${clamped}px)`;
    }, [canExpand, isExpanded]);

    const handleTouchEnd = useCallback(() => {
        if (sheetRef.current) sheetRef.current.style.transform = '';
        if (!isExpanded && dragOffset.current < -DRAG_THRESHOLD) setExpanded(true);
        else if (isExpanded && dragOffset.current > DRAG_THRESHOLD) setExpanded(false);
        dragStart.current = null;
        dragOffset.current = 0;
    }, [isExpanded]);

    const handleHeaderClick = useCallback(() => {
        if (didDrag.current) {
            didDrag.current = false;
            return;
        }
        toggle();
    }, [toggle]);

    const handleKeyDown = useCallback((e) => {
        if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            toggle();
        }
    }, [toggle]);

    return (
        <Box
            ref={sheetRef}
            sx={{
                position: 'fixed',
                bottom: 0,
                left: 0,
                right: 0,
                zIndex: 1150,
                display: 'flex',
                flexDirection: 'column',
                maxHeight: isExpanded ? '65vh' : 'none',
                transition: 'transform 0.2s ease-out',
                pb: hasSheet ? 'env(safe-area-inset-bottom, 0px)' : 0,
                ...(hasSheet && {
                    bgcolor: isDark ? 'rgba(15, 25, 20, 0.94)' : 'rgba(255, 255, 255, 0.95)',
                    backdropFilter: 'blur(20px)',
                    borderTop: isDark ? '1px solid rgba(255,255,255,0.12)' : '1px solid rgba(0,0,0,0.08)',
                    borderRadius: '18px 18px 0 0',
                    boxShadow: '0 -4px 24px rgba(0,0,0,0.18)',
                }),
            }}
        >
            {floatingActions && (
                <Box
                    sx={{
                        position: 'absolute',
                        left: 12,
                        bottom: hasSheet ? 'calc(100% + 12px)' : 'calc(12px + env(safe-area-inset-bottom, 0px))',
                        display: 'flex',
                        gap: 1,
                    }}
                >
                    {floatingActions}
                </Box>
            )}

            {hasSheet && (
                <Box
                    onTouchStart={handleTouchStart}
                    onTouchMove={handleTouchMove}
                    onTouchEnd={handleTouchEnd}
                    onClick={canExpand ? handleHeaderClick : undefined}
                    sx={{ touchAction: canExpand ? 'none' : 'auto', cursor: canExpand ? 'pointer' : 'default', flexShrink: 0 }}
                >
                    {canExpand ? (
                        <Box
                            role="button"
                            tabIndex={0}
                            aria-expanded={isExpanded}
                            aria-controls={bodyId}
                            aria-label={isExpanded ? 'Hide route details' : 'Show route details'}
                            onKeyDown={handleKeyDown}
                            sx={{
                                display: 'flex',
                                justifyContent: 'center',
                                alignItems: 'center',
                                height: 28,
                                borderRadius: '18px 18px 0 0',
                                '&:focus-visible': {
                                    outline: `2px solid ${theme.palette.primary.main}`,
                                    outlineOffset: -2,
                                },
                            }}
                        >
                            <Box sx={{
                                width: 40,
                                height: 5,
                                borderRadius: 3,
                                bgcolor: isDark ? 'rgba(255,255,255,0.35)' : 'rgba(0,0,0,0.25)',
                            }}
                            />
                        </Box>
                    ) : (
                        <Box sx={{ height: 12 }} />
                    )}

                    {!isExpanded && summary && (
                        <Box sx={{ px: 2, pb: 1.5 }}>{summary}</Box>
                    )}
                </Box>
            )}

            {canExpand && (
                <Box
                    id={bodyId}
                    hidden={!isExpanded}
                    sx={{
                        flex: 1,
                        minHeight: 0,
                        overflowY: 'auto',
                        overscrollBehavior: 'contain',
                        WebkitOverflowScrolling: 'touch',
                        touchAction: 'pan-y',
                        px: 1.5,
                        pb: 2,
                    }}
                >
                    {isExpanded && children}
                </Box>
            )}
        </Box>
    );
}
