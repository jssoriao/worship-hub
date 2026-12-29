import { MoonIcon, MonitorCogIcon, SunIcon } from 'lucide-react'
import { DropdownMenuLabel, DropdownMenuRadioGroup, DropdownMenuRadioItem } from '@/components/ui/dropdown-menu'
import { useThemeMode } from '../lib/theme-context'
import { parseMode, type ThemeMode } from '../lib/theme-mode'
const MODES: { mode: ThemeMode; label: string; icon: typeof SunIcon }[] = [
  { mode: 'dark', label: 'Dark', icon: MoonIcon },
  { mode: 'light', label: 'Light', icon: SunIcon },
  { mode: 'system', label: 'System', icon: MonitorCogIcon },
]
/** The Theme setting (Dark, Light, System) as a group of items for a dropdown menu: the account menu. */
export function ThemeSwitch() {
  const { mode, choose } = useThemeMode()
  return (
    <>
      <DropdownMenuLabel className="text-xs text-muted-foreground mobile:text-sm">Theme</DropdownMenuLabel>
      <DropdownMenuRadioGroup value={mode} onValueChange={(value) => choose(parseMode(value))}>
        {MODES.map(({ mode: m, label, icon: Icon }) => (
          // stays open, so the change can be seen
          <DropdownMenuRadioItem key={m} value={m} onSelect={(e) => e.preventDefault()} className="mobile:min-h-11 mobile:text-base">
            <Icon aria-hidden="true" />
            {label}
          </DropdownMenuRadioItem>
        ))}
      </DropdownMenuRadioGroup>
    </>
  )
}
