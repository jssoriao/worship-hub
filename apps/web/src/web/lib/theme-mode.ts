/**
 * The theme setting: Light, Dark or System, remembered per device. Dark is the default (the app is used on stage in dim
 * rooms). `data-theme` on <html> is what index.css reads; the script in index.html sets it before the first paint with the
 * same rules as `resolveTheme` here, so keep the two in step.
 */
import type { ThemeName } from '../../shared/theme'
export type ThemeMode = 'light' | 'dark' | 'system'
export const THEME_KEY = 'worship-hub:theme'
export const DEFAULT_MODE: ThemeMode = 'dark'
/** The colour of the browser's address bar and the installed app's frame, per theme (the page colour). */
export const THEME_COLOURS: Record<ThemeName, string> = { dark: '#0a162c', light: '#fbf3e6' }
export const parseMode = (value: unknown): ThemeMode => (value === 'light' || value === 'dark' || value === 'system' ? value : DEFAULT_MODE)
/** The theme to draw for a setting and the system's preference. */
export function resolveTheme(mode: ThemeMode, prefersDark: boolean): ThemeName {
  if (mode === 'system') return prefersDark ? 'dark' : 'light'
  return mode
}
const read = (key: string): string | null => {
  try {
    return localStorage.getItem(key)
  } catch {
    return null // storage blocked
  }
}
export const savedMode = (): ThemeMode => parseMode(read(THEME_KEY))
export function saveMode(mode: ThemeMode) {
  try {
    localStorage.setItem(THEME_KEY, mode)
  } catch {
    // storage blocked: the choice is not remembered
  }
}
/** Writes the theme on the page: `data-theme` and the browser's theme colour. */
export function applyThemeName(name: ThemeName, root: HTMLElement = document.documentElement) {
  root.dataset.theme = name
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', THEME_COLOURS[name])
}
