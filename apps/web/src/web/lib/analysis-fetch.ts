/** Downloads a song's analysis (kept for offline use); the rules for reading it are in analysis.ts. */
import { parseAnalysis, type Raw, type SongAnalysis } from './analysis'
import { songFile } from './api'
import { isOffline, readSaved, savedKey, timeoutSignal, writeSaved } from './saved'

/** The song's analysis, or null when it has none (or it cannot be read). */
export async function fetchAnalysis(id: string): Promise<SongAnalysis | null> {
  return getAnalysis(songFile(id, 'analysis.json'), savedKey.analysis(id))
}

/** An earlier version of the song's analysis (see listVersions in analysis-edit.ts). */
export async function fetchAnalysisVersion(id: string, file: string): Promise<SongAnalysis | null> {
  return getAnalysis(songFile(id, 'analysis', 'history', file))
}

/** `saved`: where to keep what loads, and to read it from with no network (a song's current analysis only). */
async function getAnalysis(url: string, saved?: string): Promise<SongAnalysis | null> {
  let res: Response
  const wait = timeoutSignal(8000) // a router with no internet can leave a request hanging
  try {
    res = await fetch(url, { cache: 'no-store', signal: saved ? wait.signal : undefined })
  } catch (e) {
    const copy = saved && (wait.timedOut() || isOffline(e)) ? await readSaved<Raw>(saved) : undefined
    return copy ? parseAnalysis(copy.value) : null
  } finally {
    wait.done()
  }
  if (!res.ok) return null
  const raw = (await res.json().catch(() => null)) as Raw | null
  if (raw && saved) void writeSaved(saved, raw)
  return raw ? parseAnalysis(raw) : null
}

