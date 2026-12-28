import { useEffect, useMemo, useState } from 'react'
import { fetchAnalysis } from './analysis-fetch'
import { songFile } from './api'
import { parseChart, type Chart } from './chart'
import { chartFromAnalysis } from './chart-from-analysis'
import { isOffline, readSaved, savedKey, timeoutSignal, writeSaved } from './saved'
type Loaded = { id: string; text: string | null; fromAnalysis: boolean; error: string }
/** How long a chart request may take before the kept copy is used (ms). */
const FETCH_WAIT = 8000
/**
 * A song's saved ChordPro chart, or null when it has none. It is kept on this device, and with no network the kept copy
 * is read instead (saved.ts). Rejects when it cannot be loaded and nothing was kept.
 */
export async function fetchChartText(songId: string, signal?: AbortSignal): Promise<string | null> {
  const key = savedKey.chart(songId)
  const wait = timeoutSignal(FETCH_WAIT, signal)
  try {
    // a router with no internet can leave a request hanging: after a few seconds the kept copy is used
    const r = await fetch(songFile(songId, 'chart.pro'), { signal: wait.signal })
    if (r.ok) {
      const body = await r.text()
      const text = body.trim() === '' ? null : body
      void writeSaved(key, text ?? '')
      return text
    }
    if (r.status === 404) {
      void writeSaved(key, '') // no chart.pro: the chart is built from the analysis, also with no network
      return null
    }
    throw new Error(`HTTP ${r.status}`)
  } catch (e) {
    if (signal?.aborted || !(wait.timedOut() || isOffline(e))) throw e
    const kept = await readSaved<string>(key)
    if (!kept) throw e
    return kept.value === '' ? null : kept.value
  } finally {
    wait.done()
  }
}
/**
 * A song's chart, read-only. Its saved ChordPro chart when it has one; otherwise one built in the browser
 * from its analysis (chords, lyrics, sections), which is shown only and never saved (`fromAnalysis`).
 * `chart` is null while loading and when the song has neither.
 */
export function useChart(songId: string | null, title = ''): { chart: Chart | null; fromAnalysis: boolean; loading: boolean; error: string } {
  const [loaded, setLoaded] = useState<Loaded | null>(null)
  useEffect(() => {
    if (!songId) return
    const ctl = new AbortController()
    const load = async (): Promise<Loaded> => {
      const saved = await fetchChartText(songId, ctl.signal)
      if (saved !== null) return { id: songId, text: saved, fromAnalysis: false, error: '' }
      const analysis = await fetchAnalysis(songId)
      if (!analysis || analysis.lines.length + analysis.chords.length === 0) return { id: songId, text: null, fromAnalysis: false, error: '' }
      return { id: songId, text: chartFromAnalysis(analysis, { title }), fromAnalysis: true, error: '' }
    }
    load().then(
      (l) => !ctl.signal.aborted && setLoaded(l),
      (e: unknown) => !ctl.signal.aborted && setLoaded({ id: songId, text: null, fromAnalysis: false, error: e instanceof Error ? e.message : String(e) }),
    )
    return () => ctl.abort()
  }, [songId, title])
  const current = songId && loaded?.id === songId ? loaded : null
  const text = current?.text ?? null
  const chart = useMemo(() => (text ? parseChart(text) : null), [text])
  return { chart, fromAnalysis: current?.fromAnalysis ?? false, loading: songId !== null && current === null, error: current?.error ?? '' }
}
