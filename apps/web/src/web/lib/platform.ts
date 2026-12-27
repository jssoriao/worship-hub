import { useEffect, useState } from 'react'
import { authClient } from './auth-client'
import { latestError } from './platform-api'
/**
 * Whether the signed-in person is a platform admin (users.platform_admin, not a church role). It comes from the session, which
 * can be up to 5 minutes old: it only shows or hides the Health link. The Worker checks the database on every /api/platform request.
 */
export function usePlatformAdmin(): boolean {
  const { data } = authClient.useSession()
  return (data?.user as { platformAdmin?: boolean } | undefined)?.platformAdmin === true
}
const SEEN = 'worship-hub.health-seen'
const SEEN_EVENT = 'worship-hub:health-seen'
const seen = () => {
  try {
    return localStorage.getItem(SEEN) ?? ''
  } catch {
    return ''
  }
}
/** The Health page was opened now (`serverNow` is the Worker's clock, so a wrong clock here changes nothing): the dot goes. This device only. */
export function markHealthSeen(serverNow: string) {
  try {
    localStorage.setItem(SEEN, serverNow)
  } catch {
    // storage blocked: the dot stays until the next visit
  }
  window.dispatchEvent(new Event(SEEN_EVENT))
}
/**
 * True when there are errors newer than the last time this device opened the Health page. Asks again whenever the
 * address changes (a cheap query), so the dot is as current as the person's last click.
 */
export function useUnseenErrors(enabled: boolean, where: string): boolean {
  const [latest, setLatest] = useState('')
  const [lastSeen, setLastSeen] = useState(seen)
  useEffect(() => {
    if (!enabled) return
    let live = true
    latestError().then(
      (r) => live && setLatest(r.latest ?? ''),
      () => {},
    )
    return () => {
      live = false
    }
  }, [enabled, where])
  useEffect(() => {
    const read = () => setLastSeen(seen())
    window.addEventListener(SEEN_EVENT, read)
    return () => window.removeEventListener(SEEN_EVENT, read)
  }, [])
  return enabled && latest !== '' && latest > lastSeen
}
