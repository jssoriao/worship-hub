/**
 * Data kept on this device so the pages that read a song's chart and a service still open with no network (at church,
 * on a router with no internet). Whatever loads is saved (a few KB each); when a load then fails for lack of a network,
 * the saved copy is used. It lives in the same Cache Storage as the song list (audio-cache.ts META), so signing out
 * clears it with the rest. Only reads are covered: saving something still needs the network.
 *
 *   const { value, savedAt } = await withSaved('service:abc', () => getService('abc'))
 */
import { audioCache } from './audio-cache'

interface Saved<T> {
  v: T
  at: number
}
/** Where a saved copy lives: a made-up address on this origin, never fetched. */
const addressOf = (key: string) => new URL(`/__saved/${encodeURIComponent(key)}`, typeof location === 'undefined' ? 'http://localhost' : location.origin).href

/** A load failed for lack of a network (not because the server said no). */
export function isOffline(e: unknown): boolean {
  if (typeof navigator !== 'undefined' && navigator.onLine === false) return true
  // fetch() rejects with a TypeError when nothing could be reached ("Failed to fetch", "Load failed", "NetworkError ...")
  return e instanceof TypeError && /fetch|network|load failed/i.test(e.message)
}

/**
 * A signal that aborts after `ms` or when `parent` does (AbortSignal.any and timeout are missing on older iOS Safari).
 * Call `done()` when the request ends; `timedOut()` tells the timeout from the caller's own abort.
 */
export function timeoutSignal(ms: number, parent?: AbortSignal) {
  const ctl = new AbortController()
  let late = false
  const stop = () => ctl.abort()
  const timer = setTimeout(() => {
    late = true
    ctl.abort()
  }, ms)
  if (parent?.aborted) ctl.abort()
  else parent?.addEventListener('abort', stop, { once: true })
  return {
    signal: ctl.signal,
    timedOut: () => late,
    done: () => {
      clearTimeout(timer)
      parent?.removeEventListener('abort', stop)
    },
  }
}
/** The copy saved under `key`, if there is one. */
export async function readSaved<T>(key: string): Promise<{ value: T; savedAt: number } | undefined> {
  try {
    const s = await audioCache.getJson<Saved<T>>(addressOf(key))
    return s && typeof s.at === 'number' ? { value: s.v, savedAt: s.at } : undefined
  } catch {
    return undefined
  }
}

/** Keeps `value` under `key` (best effort: a full or blocked store only means nothing is kept). */
export async function writeSaved<T>(key: string, value: T): Promise<void> {
  try {
    await audioCache.putJson(addressOf(key), { v: value, at: Date.now() } satisfies Saved<T>)
  } catch {
    // not kept
  }
}

/** Forgets what is saved under `key` (the thing no longer exists). */
export async function forgetSaved(key: string): Promise<void> {
  try {
    await audioCache.deleteJson(addressOf(key))
  } catch {
    // nothing to forget
  }
}

/**
 * Loads with `load`, saving the result. With no network it gives the saved copy instead (`savedAt` says when it was saved,
 * `fromSaved` that it is not fresh); any other failure is thrown as it is.
 */
export async function withSaved<T>(key: string, load: () => Promise<T>): Promise<{ value: T; savedAt: number | null; fromSaved: boolean }> {
  try {
    const value = await load()
    void writeSaved(key, value)
    return { value, savedAt: null, fromSaved: false }
  } catch (e) {
    if (!isOffline(e)) throw e
    const saved = await readSaved<T>(key)
    if (!saved) throw e
    return { value: saved.value, savedAt: saved.savedAt, fromSaved: true }
  }
}

/** The key under which a service, a song's chart and its analysis are saved. */
export const savedKey = {
  service: (id: string) => `service:${id}`,
  // these two are not tied to an id of their own, so they carry the church's
  services: (churchId: string) => `services:${churchId}`,
  nextService: (churchId: string, from: string) => `next-service:${churchId}:${from}`,
  chart: (songId: string) => `chart:${songId}`,
  analysis: (songId: string) => `analysis:${songId}`,
}
