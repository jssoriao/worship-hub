import { createContext, useContext } from 'react'
import type { ThemeName } from '../../shared/theme'
import type { ThemeMode } from './theme-mode'
/** The theme setting, the theme it gives now, and whether Light is offered to this person. */
export interface ThemeValue {
  mode: ThemeMode
  theme: ThemeName
  /** picks a setting and remembers it on this device */
  choose: (mode: ThemeMode) => void
}
/** Outside the provider (tests): Dark, no Light. */
export const ThemeContext = createContext<ThemeValue>({ mode: 'dark', theme: 'dark', choose: () => {} })
export const useThemeMode = () => useContext(ThemeContext)
