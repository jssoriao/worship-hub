import { AudioLinesIcon, CalendarDaysIcon, FileMusicIcon, HeartPulseIcon, HouseIcon, LibraryIcon, ListMusicIcon, PianoIcon, UsersIcon } from 'lucide-react'

/**
 * The pages, in sidebar order. `admin` pages show only to people who may manage members, and the
 * sidebar groups them under a separator below the other pages; `owner` pages (not ready for everyone
 * yet) only to the church's owners. Arrange is in the admin group for now, though owner only. `platform` pages
 * (Health) show only to the platform admin (users.platform_admin, not a church role), in a group of their own
 * below the admin pages and never on Home; hiding the link is cosmetic, the Worker's /api/platform check is the protection.
 */
export const PAGES = [
  { to: '/', label: 'Home', icon: HouseIcon, end: true, admin: false, owner: false, platform: false },
  { to: '/practice', label: 'Practice', icon: AudioLinesIcon, end: false, admin: false, owner: false, platform: false },
  { to: '/charts', label: 'Charts', icon: FileMusicIcon, end: false, admin: false, owner: false, platform: false },
  { to: '/services', label: 'Services', icon: CalendarDaysIcon, end: false, admin: false, owner: false, platform: false },
  { to: '/midi', label: 'MIDI', icon: PianoIcon, end: false, admin: false, owner: false, platform: false },
  { to: '/manage-songs', label: 'Songs', icon: LibraryIcon, end: false, admin: true, owner: false, platform: false, group: 'admin' },
  { to: '/arrange', label: 'Arrange', icon: ListMusicIcon, end: false, admin: false, owner: true, platform: false, group: 'admin' },
  { to: '/members', label: 'Members', icon: UsersIcon, end: false, admin: true, owner: false, platform: false, group: 'admin' },
  { to: '/platform/health', label: 'Health', icon: HeartPulseIcon, end: false, admin: false, owner: false, platform: true, group: 'platform' },
] as const

/** Whether a page sits in the sidebar's admin group (under the separator). */
export const inAdminGroup = (page: (typeof PAGES)[number]) => 'group' in page && page.group === 'admin'

/** Whether a page sits in the sidebar's platform group (the last, under its own separator). */
export const inPlatformGroup = (page: (typeof PAGES)[number]) => 'group' in page && page.group === 'platform'
/** Whether this person is shown the page in the sidebar and on Home (and may open it). */
export function pageShown(page: (typeof PAGES)[number], who: { mayManage: boolean; role: string | null; platformAdmin?: boolean }): boolean {
  return (!page.admin || who.mayManage) && (!page.owner || who.role === 'owner') && (!page.platform || who.platformAdmin === true)
}
