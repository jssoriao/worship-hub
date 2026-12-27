/**
 * Sharing songs with another church: what `pnpm songs:share` does, kept apart so tests can run it against
 * an in-memory database and file store. The target church gets its own song row with the SAME audio id, so
 * the stems (library/<audioId>/stems/) are not copied at all. Only the small per-church files are copied
 * (analysis.json, chart.pro; not the analysis history), after which each church edits its own copy.
 */
import { and, asc, eq, isNull } from 'drizzle-orm'
import { createSong } from '../../api/data.ts'
import { songKey } from '../../api/keys.ts'
import type { Db } from '../../db/client.ts'
import { songs } from '../../db/schema/index.ts'
import type { Church } from './songs-db.ts'
import type { ObjectStore, R2Entry } from './r2.ts'
/** The per-church files that are copied, with their content types. */
const COPIED = [
  { file: 'analysis.json', contentType: 'application/json' },
  { file: 'chart.pro', contentType: 'text/plain; charset=utf-8' },
] as const
export interface ShareItem {
  title: string
  /** the title the target church gets */
  as: string
  action: 'copy' | 'skip' | 'refuse'
  /** why it is skipped or refused */
  reason?: string
  /** the files that exist at the source, with their sizes */
  files: { name: string; bytes: number }[]
  source?: { id: string; audioId: string | null; artist: string | null; key: string | null; bpm: number | null; meter: number | null; stems: boolean }
}
export interface SharePlan {
  from: Church
  to: Church
  items: ShareItem[]
}
const columns = { id: songs.id, title: songs.title, audioId: songs.audioId, archivedAt: songs.archivedAt, artist: songs.artist, key: songs.musicKey, bpm: songs.bpm, meter: songs.meter, stems: songs.hasStems }
/** `titles` of the source church, or 'all' of its songs. `as` renames the one song shared. Reads only. */
export async function planShare(db: Db, store: ObjectStore, from: Church, to: Church, titles: string[] | 'all', as?: string): Promise<SharePlan> {
  if (from.id === to.id) throw new Error('The source and the target are the same church.')
  if (as !== undefined && (titles === 'all' || titles.length !== 1)) throw new Error('--as works with exactly one song title.')
  if (as !== undefined && !as.trim()) throw new Error('--as needs a title.')
  const rows = await db.select(columns).from(songs).where(eq(songs.organizationId, from.id)).orderBy(asc(songs.title))
  const wanted = titles === 'all' ? rows : titles.map((t) => rows.find((r) => r.title === t) ?? { missing: t })
  const taken = new Set((await db.select({ title: songs.title }).from(songs).where(eq(songs.organizationId, to.id))).map((r) => r.title))
  const items: ShareItem[] = []
  for (const row of wanted) {
    if ('missing' in row) {
      items.push({ title: row.missing, as: row.missing, action: 'refuse', reason: `not a song of ${from.name} (the title must match exactly)`, files: [] })
      continue
    }
    const target = (as ?? row.title).trim()
    const base = { title: row.title, as: target, files: [] as ShareItem['files'], source: { id: row.id, audioId: row.audioId, artist: row.artist, key: row.key, bpm: row.bpm, meter: row.meter, stems: row.stems } }
    const refused = row.archivedAt ? 'archived' : !row.audioId ? 'its stems are not in the shared library yet (no audio id)' : null
    if (refused) {
      items.push({ ...base, action: 'refuse', reason: refused })
      continue
    }
    if (taken.has(target)) {
      items.push({ ...base, action: 'skip', reason: `${to.name} has a song with this title already` })
      continue
    }
    for (const { file } of COPIED) {
      const key = songKey(from.id, row.id, [file])
      const bytes = key ? await store.read(key) : null
      if (bytes) base.files.push({ name: file, bytes: bytes.byteLength })
    }
    items.push({ ...base, action: 'copy' })
  }
  return { from, to, items }
}
export function describeShare(plan: SharePlan): string[] {
  const lines = [`Share from ${plan.from.name} to ${plan.to.name}`]
  for (const it of plan.items) {
    const what = it.action === 'copy' ? `will share${it.as !== it.title ? ` as "${it.as}"` : ''}: same stems (not copied), copy ${it.files.map((f) => `${f.name} (${(f.bytes / 1024).toFixed(1)} KB)`).join(', ') || 'no analysis or chart'}` : `${it.action === 'skip' ? 'skipped' : 'REFUSED'}: ${it.reason}`
    lines.push(`  "${it.title}": ${what}`)
  }
  return lines
}
/** Creates the rows and copies the small files for the items to copy. Returns the titles shared. */
export async function applyShare(db: Db, store: ObjectStore, plan: SharePlan, createdBy: string | null = null, log: (line: string) => void = () => {}): Promise<string[]> {
  const done: string[] = []
  for (const it of plan.items) {
    if (it.action !== 'copy' || !it.source?.audioId) continue
    const made = await createSong(db, plan.to.id, createdBy, it.as, { artist: it.source.artist, key: it.source.key, bpm: it.source.bpm, meter: it.source.meter, stems: it.source.stems, audioId: it.source.audioId })
    if (made === 'exists') {
      log(`  "${it.as}": ${plan.to.name} has it already, skipped`)
      continue
    }
    try {
      for (const { file, contentType } of COPIED) {
        const from = songKey(plan.from.id, it.source.id, [file])
        const to = songKey(plan.to.id, made.id, [file])
        const bytes = from ? await store.read(from) : null
        if (!bytes || !from || !to) continue
        const entry: R2Entry = { key: from, size: bytes.byteLength, etag: '', contentType }
        await store.copy(entry, to)
      }
    } catch (error) {
      // no half-made song: the row goes, so the same command can run again
      await db.delete(songs).where(and(eq(songs.organizationId, plan.to.id), eq(songs.id, made.id), isNull(songs.archivedAt)))
      throw error
    }
    log(`  "${it.as}": shared`)
    done.push(it.as)
  }
  return done
}
