import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
    plugins: [react()],
    server: {
        port: 5173,
        open: true,
        proxy: {
            '/api': {
                target: 'http://localhost:8000',
                changeOrigin: true,
            },
        },
    },
    // MapLibre creates its worker as an ES module worker.
    worker: {
        format: 'es',
    },
    build: {
        // The MapLibre chunk (~1 MB, ~280 kB gzip) is loaded lazily after the
        // app shell; everything else stays well below this limit.
        chunkSizeWarningLimit: 1100,
        rollupOptions: {
            output: {
                manualChunks(id) {
                    if (!id.includes('node_modules')) return undefined;
                    // Check MapLibre first: the Leaflet binding must stay in the lazy chunk.
                    if (id.includes('maplibre')) return 'maplibre';
                    if (id.includes('leaflet')) return 'leaflet';
                    if (id.includes('@mui') || id.includes('@emotion')) return 'mui';
                    if (/[\\/]node_modules[\\/](react|react-dom|scheduler)[\\/]/.test(id)) return 'react';
                    return undefined;
                },
            },
        },
    },
});
