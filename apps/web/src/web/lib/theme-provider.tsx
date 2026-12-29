import { useCallback, useLayoutEffect, useMemo, useState, useSyncExternalStore, type ReactNode } from 'react'
import { ThemeContext } from './theme-context'
import { applyThemeName, resolveTheme, saveMode, savedMode, type ThemeMode } from './theme-mode'
const DARK = '(prefers-color-scheme: dark)'
function subscribe(onChange: () => void) {
  const query = window.matchMedia(DARK)
  query.addEventListener('change', onChange)
  return () => query.removeEventListener('change', onChange)
}
/**
 * Decides the theme from the person's setting and the system's preference, and writes it on the page as `data-theme`
 * (index.css reads it). System follows the device live. See theme-mode.ts for the rules.
 */
export function ThemeProvider({ children }: { children: ReactNode }) {
  const [mode, setMode] = useState<ThemeMode>(savedMode)
  const prefersDark = useSyncExternalStore(subscribe, () => window.matchMedia(DARK).matches, () => true)
  const theme = resolveTheme(mode, prefersDark)
  const choose = useCallback((next: ThemeMode) => {
    setMode(next)
    saveMode(next)
  }, [])
  // before the first paint, so there is no flash of the wrong theme
  useLayoutEffect(() => applyThemeName(theme), [theme])
  const value = useMemo(() => ({ mode, theme, choose }), [mode, theme, choose])
  return <ThemeContext.Provider value={value}>{children}</ThemeContext.Provider>
}
