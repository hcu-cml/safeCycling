import { createContext, useContext } from 'react';

/** Light/dark mode state shared with every theme toggle. */
export const ColorModeContext = createContext({
    mode: 'light',
    toggleMode: () => {},
});

export function useColorMode() {
    return useContext(ColorModeContext);
}

const STORAGE_KEY = 'safe-cycling:color-mode';

/** Stored choice first, then the OS preference. */
export function getInitialMode() {
    try {
        const stored = window.localStorage.getItem(STORAGE_KEY);
        if (stored === 'light' || stored === 'dark') return stored;
    } catch {
        // Storage can be unavailable (private mode, blocked cookies).
    }
    try {
        return window.matchMedia?.('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
    } catch {
        return 'light';
    }
}

export function storeMode(mode) {
    try {
        window.localStorage.setItem(STORAGE_KEY, mode);
    } catch {
        // Ignore — the choice simply won't persist.
    }
}
