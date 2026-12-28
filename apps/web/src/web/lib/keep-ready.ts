/**
 * Keeping a service ready for use with no network: the charts and analyses of its songs (a few KB each) are loaded and
 * saved whenever the service is on screen with a network, so they open at church on a router with no internet.
 * The stems are not part of this (they are large, and live mode plays nothing); Practice's "Save offline" keeps those.
 */
import { useEffect, useState } from 'react'
import { fetchAnalysis } from './analysis-fetch'
import { fetchChartText } from './use-chart'
import { isOffline, readSaved, savedKey } from './saved'
import type { ServiceFull } from './services-api'

/** A song of a service that has a chart to show: not a plain item, header or position, and not archived. */
export interface ServiceSong {
  songId: string
  title: string
  /** the key this service plays it in, when set */
  key: string
  /** the song's own key */
  songKey: string | null
  /** the line's id in the service */
  itemId: string
}
export function songsOf(service: Pick<ServiceFull, 'items'>): ServiceSong[] {
  return service.items.flatMap((item) =>
    item.kind === 'song' && item.songId && !item.archived ? [{ songId: item.songId, title: item.title ?? '', key: item.key ?? '', songKey: item.songKey ?? null, itemId: item.id }] : [],
  )
}

export interface ReadyStatus {
  /** songs whose chart is saved (an empty one means it is built from the saved analysis) on this device */
  saved: number
  total: number
  /** titles of the songs that are not */
  missing: string[]
}
/** What is saved for the songs of `service`, without loading anything. */
export async function readyStatus(service: Pick<ServiceFull, 'items'>): Promise<ReadyStatus> {
  const songs = songsOf(service)
  const have = await Promise.all(songs.map(async (s) => (await readSaved(savedKey.chart(s.songId))) !== undefined))
  return { saved: have.filter(Boolean).length, total: songs.length, missing: songs.filter((_, i) => !have[i]).map((s) => s.title) }
}

/** Short words for a status ("Ready offline ✓", "2 of 3 saved offline"); empty when the service has no songs or it is not known yet. */
export function readyLabel(status: ReadyStatus | null): string {
  if (!status || status.total === 0) return ''
  return status.saved === status.total ? 'Ready offline ✓' : `${status.saved} of ${status.total} saved offline`
}
/** How many songs are loaded at once. */
const AT_ONCE = 3
/**
 * Loads and saves the chart and the analysis of each song of the service (saving happens inside the loads). Stops quietly
 * with no network: whatever was saved before stays. Resolves with what is saved afterwards.
 */
export async function keepServiceReady(service: Pick<ServiceFull, 'items'>, signal?: AbortSignal): Promise<ReadyStatus> {
  const songs = songsOf(service)
  let next = 0
  let offline = false
  const worker = async () => {
    while (!offline && !signal?.aborted && next < songs.length) {
      const song = songs[next++]
      try {
        await Promise.all([fetchChartText(song.songId, signal), fetchAnalysis(song.songId)])
      } catch (e) {
        if (isOffline(e)) offline = true
        // a song that cannot be loaded (removed, no access) is skipped
      }
    }
  }
  await Promise.all(Array.from({ length: Math.min(AT_ONCE, songs.length) }, worker))
  return readyStatus(service)
}

/**
 * Keeps `service` ready while it is on screen (once per service), and says how many of its songs are saved. `status` is
 * null until known.
 */
export function useKeepReady(service: Pick<ServiceFull, 'id' | 'items'> | null): ReadyStatus | null {
  const [status, setStatus] = useState<{ id: string; value: ReadyStatus } | null>(null)
  const id = service?.id
  // a change in the setlist (a song added) is a new load
  const songsKey = service ? songsOf(service).map((s) => s.songId).join(',') : ''
  useEffect(() => {
    if (!service || !id) return
    const ctl = new AbortController()
    const done = (value: ReadyStatus) => !ctl.signal.aborted && setStatus({ id, value })
    void readyStatus(service).then(done)
    void keepServiceReady(service, ctl.signal).then(done)
    return () => ctl.abort()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [id, songsKey])
  return status && status.id === id ? status.value : null
}
