/**
 * Moves existing songs' stems from their own folder (churches/<org>/songs/<song>/stems/) to the shared
 * layout (library/<audio>/stems/) and sets songs.audio_id. The copy runs inside Cloudflare (the mover
 * Worker, src/mover); this side sends small JSON requests and checks the result.
 *
 * Two phases, each safe to repeat:
 *  1. migrate: copy, check that both sides have the same keys and sizes, then set audio_id (only while it
 *     is still null). The legacy stems stay, so a Worker that has not seen the new row still finds them.
 *  2. finish: for songs that have an audio_id and still have legacy stems, check the shared copy again and
 *     delete the legacy stems. Refuses a song until 30 s after its audio_id was set (the Worker remembers a song row for 30 s; updated_at records when).
 * analysis.json, chart.pro and the analysis history are never touched.
 *
 * The audio id comes from the song's id (not its title), so a run that stopped halfway resumes into the
 * same folder instead of leaving a stray copy.
 */
import { createHash } from 'node:crypto'
import { and, eq, isNotNull, isNull } from 'drizzle-orm'
import type { Db } from '../../db/client.ts'
import { songs } from '../../db/schema/index.ts'
import { ID_ALPHABET, ID_PREFIX } from '../../shared/ids.ts'
export interface MoverFile {
  key: string
  size: number
}
/** What the mover Worker offers (src/mover/handler.ts). */
export interface Mover {
  list(prefix: string): Promise<MoverFile[]>
  copy(from: string, to: string, limit: number): Promise<{ copied: number; skipped: number; remaining: number }>
  delete(prefix: string, limit: number): Promise<{ deleted: number; remaining: number }>
}
export const legacyStems = (orgId: string, songId: string) => `churches/${orgId}/songs/${songId}/stems/`
export const sharedStems = (audioId: string) => `library/${audioId}/stems/`
/** The audio id a song's stems get when they move: stable per song, so a repeated run lands in the same folder. */
export function audioIdFor(songId: string): string {
  const digest = createHash('sha256').update(`audio:${songId}`).digest()
  let out = ''
  for (let i = 0; out.length < 24; i++) out += ID_ALPHABET[digest[i] % ID_ALPHABET.length]
  return `${ID_PREFIX.audio}_${out}`
}
export interface SongToMove {
  id: string
  organizationId: string
  title: string
  audioId: string | null
  updatedAt: Date
}
export interface MigrateOptions {
  orgId?: string
  title?: string
  dryRun?: boolean
  /** the clock, for tests */
  now?: Date
  log?: (line: string) => void
}
export interface SongResult {
  songId: string
  title: string
  status: 'migrated' | 'planned' | 'skipped' | 'failed'
  files: number
  bytes: number
  note?: string
}
const BATCH = 20
/** The Worker remembers a song row for 30 s: legacy stems may go only after that long since audio_id was set. */
export const MEMO_MS = 30_000
const mb = (bytes: number) => `${(bytes / 1048576).toFixed(1)} MB`
const sum = (files: MoverFile[]) => files.reduce((t, f) => t + f.size, 0)
async function candidates(db: Db, opts: MigrateOptions, migrated: boolean): Promise<SongToMove[]> {
  const rows = await db
    .select({ id: songs.id, organizationId: songs.organizationId, title: songs.title, audioId: songs.audioId, updatedAt: songs.updatedAt })
    .from(songs)
    .where(and(eq(songs.hasStems, true), migrated ? isNotNull(songs.audioId) : isNull(songs.audioId)))
  return rows.filter((r) => (!opts.orgId || r.organizationId === opts.orgId) && (!opts.title || r.title === opts.title))
}
/** Same keys and same sizes on both sides (the part after the folder). */
function sameFiles(from: string, a: MoverFile[], to: string, b: MoverFile[]): string | null {
  const left = new Map(a.map((f) => [f.key.slice(from.length), f.size]))
  const right = new Map(b.map((f) => [f.key.slice(to.length), f.size]))
  for (const [name, size] of left) if (right.get(name) !== size) return `${name} is ${right.has(name) ? `${right.get(name)} bytes there, ${size} here` : 'missing'} in the shared copy`
  return right.size === left.size ? null : 'the shared copy has files the legacy folder does not'
}
/** Phase 1. Returns one result per song that is still to move. */
export async function migrateSongs(db: Db, mover: Mover, opts: MigrateOptions = {}): Promise<SongResult[]> {
  const log = opts.log ?? (() => {})
  const results: SongResult[] = []
  for (const song of await candidates(db, opts, false)) {
    const result = (r: Omit<SongResult, 'songId' | 'title'>): SongResult => ({ songId: song.id, title: song.title, ...r })
    const from = legacyStems(song.organizationId, song.id)
    const files = await mover.list(from)
    if (files.length === 0) {
      results.push(result({ status: 'skipped', files: 0, bytes: 0, note: 'no stems in its folder' }))
      log(`  ${song.id}: no stems in its folder, skipped`)
      continue
    }
    if (opts.dryRun) {
      results.push(result({ status: 'planned', files: files.length, bytes: sum(files) }))
      log(`  ${song.id}: ${files.length} file(s), ${mb(sum(files))}`)
      continue
    }
    const audioId = audioIdFor(song.id)
    const to = sharedStems(audioId)
    try {
      for (let guard = 0; guard < 10000; guard++) {
        const step = await mover.copy(from, to, BATCH)
        if (step.remaining === 0) break
        if (step.copied === 0) throw new Error('the copy made no progress')
      }
      const problem = sameFiles(from, await mover.list(from), to, await mover.list(to))
      if (problem) throw new Error(problem)
    } catch (error) {
      const note = error instanceof Error ? error.message : String(error)
      results.push(result({ status: 'failed', files: files.length, bytes: sum(files), note }))
      log(`  ${song.id}: NOT migrated, ${note}`)
      continue
    }
    const updated = await db
      .update(songs)
      .set({ audioId, updatedAt: opts.now ?? new Date() })
      .where(and(eq(songs.id, song.id), isNull(songs.audioId)))
      .returning({ id: songs.id })
    results.push(result({ status: 'migrated', files: files.length, bytes: sum(files), note: updated.length === 0 ? 'audio_id was set by someone else meanwhile' : undefined }))
    log(`  ${song.id}: copied and checked ${files.length} file(s), ${mb(sum(files))}, audio ${audioId}`)
  }
  return results
}
/** Phase 2: deletes the legacy stems of songs that already have an audio_id, after checking the shared copy again. */
export async function finishSongs(db: Db, mover: Mover, opts: MigrateOptions = {}): Promise<SongResult[]> {
  const log = opts.log ?? (() => {})
  const results: SongResult[] = []
  for (const song of await candidates(db, opts, true)) {
    const result = (r: Omit<SongResult, 'songId' | 'title'>): SongResult => ({ songId: song.id, title: song.title, ...r })
    const from = legacyStems(song.organizationId, song.id)
    const files = await mover.list(from)
    if (files.length === 0) continue
    // updated_at is set together with audio_id (and moves on with any later edit, which only waits longer)
    const waitMs = MEMO_MS - ((opts.now ?? new Date()).getTime() - song.updatedAt.getTime())
    if (waitMs > 0) {
      const note = `audio_id was set less than 30 s ago, wait ${Math.ceil(waitMs / 1000)} s and run --finish again`
      results.push(result({ status: 'skipped', files: files.length, bytes: sum(files), note }))
      log(`  ${song.id}: legacy stems kept, ${note}`)
      continue
    }
    if (opts.dryRun) {
      results.push(result({ status: 'planned', files: files.length, bytes: sum(files) }))
      log(`  ${song.id}: would delete ${files.length} legacy file(s), ${mb(sum(files))}`)
      continue
    }
    const to = sharedStems(song.audioId!)
    const problem = sameFiles(from, files, to, await mover.list(to))
    if (problem) {
      results.push(result({ status: 'failed', files: files.length, bytes: sum(files), note: problem }))
      log(`  ${song.id}: legacy stems kept, ${problem}`)
      continue
    }
    for (let guard = 0; guard < 10000; guard++) {
      const step = await mover.delete(from, BATCH)
      if (step.remaining === 0) break
    }
    results.push(result({ status: 'migrated', files: files.length, bytes: sum(files) }))
    log(`  ${song.id}: deleted ${files.length} legacy file(s), ${mb(sum(files))}`)
  }
  return results
}
export const describeResults = (results: SongResult[], what: string): string => {
  const count = (s: SongResult['status']) => results.filter((r) => r.status === s)
  const done = count('migrated').concat(count('planned'))
  return `${what}: ${done.length} song(s), ${done.reduce((t, r) => t + r.files, 0)} file(s), ${mb(done.reduce((t, r) => t + r.bytes, 0))}; skipped ${count('skipped').length}, failed ${count('failed').length}`
}
