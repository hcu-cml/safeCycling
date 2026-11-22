import L from 'leaflet';

/**
 * Neutral start/end markers (styled in index.css): a white "A" disc for the
 * start and a dark "B" pin for the destination. Self-contained divIcons, so
 * no external marker images are loaded.
 */
export const startIcon = L.divIcon({
    className: 'sc-marker-icon',
    html: '<div class="sc-marker sc-marker--start" aria-hidden="true"><span>A</span></div>',
    iconSize: [30, 30],
    iconAnchor: [15, 15],
});

export const endIcon = L.divIcon({
    className: 'sc-marker-icon',
    html: '<div class="sc-marker sc-marker--end" aria-hidden="true"><span>B</span></div>',
    iconSize: [30, 30],
    iconAnchor: [15, 36],
});
