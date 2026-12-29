/** Church branding on the page; the rules and colour maths are in src/shared/theme.ts (the CLI uses them too). */
import { themeVariables, type ChurchTheme, type ThemeName } from '../../shared/theme'
export * from '../../shared/theme'
/** Every variable a church theme can set: the ones it does not set go back to the palette in index.css. */
const VARIABLES = ['--brand', '--brand-2', '--brand-foreground', '--brand-hue', '--surface-hue', '--highlight', '--ring']
/** Puts a church's theme on the page for the theme in use; with no theme, the default palette. */
export function applyTheme(theme: ChurchTheme, mode: ThemeName, root: HTMLElement = document.documentElement) {
  const vars = themeVariables(theme, mode)
  for (const name of VARIABLES) {
    if (name in vars) root.style.setProperty(name, vars[name])
    else root.style.removeProperty(name)
  }
}
