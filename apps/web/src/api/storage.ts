/**
 * How much of the R2 bucket each church uses, for the platform admin's Health page. R2 has no size per
 * prefix, and listing is not used, so the size of what a song has is read from what is there:
 *
 *   stems   the manifest (stems/manifest.json) names the qualities offered ("tiers", each with its bytes) and
 *           the files; one file of each tier is looked at (head) to be sure it is really uploaded, and only
 *           the tiers that are there are counted. An older manifest with no tiers has its stems looked at one by one.
 *   small   analysis.json and chart.pro of a song (head). Saved versions under analysis/history/ are not counted
 *           (they need a listing, and are a few hundred KB in all).
 *
 * Stems of songs with an audio id live once under library/<audioId>/ and may be used by several churches:
 * they are counted once in the total, and each church shows them as "stems it uses" with who it shares them with.
 *
 * Work is bounded: a request makes at most OP_BUDGET bucket calls (the free plan allows 50 subrequests per
 * request) and the answers are kept in one small object in the bucket (CACHE_KEY, not under any church's or
 * song's prefix, so no song route reaches it) for CACHE_HOURS. A first look at 50 songs takes a few requests:
 * `pending` says how many things are still to count, and the page asks again until it is 0.
 */
import { audioKey, songKey } from './keys.ts'
import type { InventorySong } from './platform-data.ts'
export const CACHE_KEY = 'platform/storage-cache.json'
export const CACHE_HOURS = 6
export const OP_BUDGET = 24
const TIERS = ['standard', 'saver', 'original'] as const
const MANIFEST_MAX = 4 * 1024 * 1024
const FILES_MAX = 40
type Bucket = Pick<R2Bucket, 'get' | 'head' | 'put'>
interface Entry {
  bytes: number
  /** per quality (stems only) */
  tiers: Record<string, number>
  /** when it was counted, ms */
  at: number
}
interface CacheFile {
  v: 1
  entries: Record<string, Entry>
}
interface Unit {
  /** audio:<audioId>, own:<songId> (stems in the song's own folder) or small:<songId> */
  id: string
  /** the key of a file under this unit, or null for an unsafe name */
  keyFor: (rest: string[]) => string | null
  kind: 'stems' | 'small'
}
type Ops = { n: number }
const decode = (file: string) => {
  try {
    return decodeURIComponent(file)
  } catch {
    return file
  }
}
/** The path of a stem inside stems/ for a quality (the original sits next to the manifest). */
const tierPath = (tier: string, file: string) => (tier === 'original' ? [file] : [tier, file])
const sizeOf = async (bucket: Bucket, key: string | null, ops: Ops): Promise<number | null> => {
  if (!key) return null
  ops.n++
  return (await bucket.head(key))?.size ?? null
}
async function countStems(bucket: Bucket, unit: Unit, ops: Ops): Promise<Omit<Entry, 'at'>> {
  const manifestKey = unit.keyFor(['stems', 'manifest.json'])
  if (!manifestKey) return { bytes: 0, tiers: {} }
  ops.n++
  const object = await bucket.get(manifestKey)
  if (!object) return { bytes: 0, tiers: {} }
  let manifest: { tiers?: unknown; stems?: unknown } = {}
  if (object.size <= MANIFEST_MAX) {
    try {
      manifest = (JSON.parse(await object.text()) as typeof manifest | null) ?? {}
    } catch {
      // not a manifest: nothing of it is counted but its own size
    }
  } else {
    await object.body.cancel()
  }
  const files = (Array.isArray(manifest.stems) ? (manifest.stems as { file?: unknown }[]) : [])
    .flatMap((s) => (typeof s?.file === 'string' ? [decode(s.file)] : []))
    .slice(0, FILES_MAX)
  const keyOf = (tier: string, file: string) => unit.keyFor(['stems', ...tierPath(tier, file)])
  const offered = (Array.isArray(manifest.tiers) ? (manifest.tiers as { id?: unknown; bytes?: unknown }[]) : []).flatMap((t) =>
    typeof t?.id === 'string' && (TIERS as readonly string[]).includes(t.id) ? [{ id: t.id, bytes: typeof t.bytes === 'number' && t.bytes > 0 ? t.bytes : 0 }] : [],
  )
  const tiers: Record<string, number> = {}
  if (offered.length === 0) {
    // an older single-quality layout: the files next to the manifest
    let bytes = 0
    for (const file of files) bytes += (await sizeOf(bucket, keyOf('original', file), ops)) ?? 0
    return { bytes: object.size + bytes, tiers: bytes ? { original: bytes } : {} }
  }
  for (const tier of offered) {
    // the manifest says what is offered; one file of it must really be there
    if (files.length === 0 || (await sizeOf(bucket, keyOf(tier.id, files[0]), ops)) === null) continue
    if (tier.bytes > 0) {
      tiers[tier.id] = tier.bytes
      continue
    }
    let bytes = 0
    for (const file of files) bytes += (await sizeOf(bucket, keyOf(tier.id, file), ops)) ?? 0
    tiers[tier.id] = bytes
  }
  return { bytes: object.size + Object.values(tiers).reduce((a, b) => a + b, 0), tiers }
}
async function countSmall(bucket: Bucket, unit: Unit, ops: Ops): Promise<Omit<Entry, 'at'>> {
  const sizes = await Promise.all(['analysis.json', 'chart.pro'].map((file) => sizeOf(bucket, unit.keyFor([file]), ops)))
  return { bytes: sizes.reduce<number>((a, b) => a + (b ?? 0), 0), tiers: {} }
}
async function readCache(bucket: Bucket, ops: Ops): Promise<CacheFile> {
  ops.n++
  try {
    const object = await bucket.get(CACHE_KEY)
    const file = object ? ((await object.json()) as CacheFile) : null
    if (file?.v === 1 && file.entries && typeof file.entries === 'object') return file
  } catch {
    // unreadable: counted again
  }
  return { v: 1, entries: {} }
}
export interface ChurchStorage {
  id: string
  name: string
  songs: { active: number; archived: number }
  /** the church's own files: analysis, charts, and stems kept in a song's own folder */
  ownBytes: number
  /** stems it uses from the shared library (each counted in full here; the total counts them once) */
  libraryBytes: number
  /** the other churches that use some of the same library stems */
  sharedWith: { id: string; name: string; audio: number; bytes: number }[]
}
export interface StorageReport {
  /** when this answer was made, ms */
  at: number
  /** the oldest count it is made from, ms (null when nothing is counted yet) */
  countedAt: number | null
  /** things still to count or recount; the page asks again until this is 0 */
  pending: number
  /** things that could not be counted (their size is missing or from an earlier count) */
  failed: number
  totalBytes: number
  /** library stems used by more than one church, counted once */
  sharedBytes: number
  churches: ChurchStorage[]
}
/**
 * The storage report. `recountBefore` (ms) makes every count older than that stale (the Refresh button).
 * Counts what is missing or stale, within the budget, and keeps them; whatever is not counted yet is `pending`.
 */
export async function storageReport(opts: {
  bucket: Bucket
  churches: { id: string; name: string }[]
  songs: InventorySong[]
  now?: number
  recountBefore?: number
  budget?: number
}): Promise<StorageReport> {
  const { bucket, churches, songs } = opts
  const now = opts.now ?? Date.now()
  const budget = opts.budget ?? OP_BUDGET
  const staleBefore = Math.max(now - CACHE_HOURS * 3_600_000, opts.recountBefore ?? 0)
  const ops: Ops = { n: 0 }
  const units: Unit[] = []
  const audioIds = new Set<string>()
  for (const s of songs) {
    if (s.audioId !== null) {
      if (!audioIds.has(s.audioId)) {
        audioIds.add(s.audioId)
        const audioId = s.audioId
        units.push({ id: `audio:${audioId}`, kind: 'stems', keyFor: (rest) => audioKey(audioId, rest) })
      }
    } else if (s.hasStems) {
      units.push({ id: `own:${s.id}`, kind: 'stems', keyFor: (rest) => songKey(s.churchId, s.id, rest) })
    }
    units.push({ id: `small:${s.id}`, kind: 'small', keyFor: (rest) => songKey(s.churchId, s.id, rest) })
  }
  const cache = await readCache(bucket, ops)
  // forget what no song needs any more
  const wanted = new Set(units.map((u) => u.id))
  let changed = false
  for (const id of Object.keys(cache.entries)) {
    if (!wanted.has(id)) {
      delete cache.entries[id]
      changed = true
    }
  }
  const todo = units.filter((u) => (cache.entries[u.id]?.at ?? -1) < staleBefore)
  let failed = 0
  let done = 0
  // a few at a time; no new group is started once the budget is used (a group may go a little over)
  for (let i = 0; i < todo.length && ops.n < budget; i += 4) {
    const group = todo.slice(i, i + 4)
    await Promise.all(
      group.map(async (unit) => {
        try {
          const counted = unit.kind === 'stems' ? await countStems(bucket, unit, ops) : await countSmall(bucket, unit, ops)
          cache.entries[unit.id] = { ...counted, at: now }
          done++
          changed = true
        } catch (error) {
          failed++
          console.error(JSON.stringify({ event: 'storage-count-failed', unit: unit.id.split(':')[0], reason: error instanceof Error ? error.name : 'unknown' }))
        }
      }),
    )
  }
  if (changed) {
    try {
      await bucket.put(CACHE_KEY, JSON.stringify(cache), { httpMetadata: { contentType: 'application/json' } })
    } catch (error) {
      console.error(JSON.stringify({ event: 'storage-cache-failed', reason: error instanceof Error ? error.name : 'unknown' }))
    }
  }
  const pending = todo.length - done
  const bytes = (id: string) => cache.entries[id]?.bytes ?? 0
  // who uses which library audio
  const usedBy = new Map<string, Set<string>>()
  for (const s of songs) if (s.audioId !== null) (usedBy.get(s.audioId) ?? usedBy.set(s.audioId, new Set()).get(s.audioId)!).add(s.churchId)
  const name = new Map(churches.map((c) => [c.id, c.name]))
  const out: ChurchStorage[] = churches.map((c) => {
    const mine = songs.filter((s) => s.churchId === c.id)
    const own = mine.reduce((n, s) => n + bytes(`small:${s.id}`) + (s.audioId === null && s.hasStems ? bytes(`own:${s.id}`) : 0), 0)
    const audio = [...new Set(mine.flatMap((s) => (s.audioId ? [s.audioId] : [])))]
    const shared = new Map<string, { audio: number; bytes: number }>()
    for (const a of audio) {
      for (const other of usedBy.get(a) ?? []) {
        if (other === c.id) continue
        const row = shared.get(other) ?? { audio: 0, bytes: 0 }
        row.audio++
        row.bytes += bytes(`audio:${a}`)
        shared.set(other, row)
      }
    }
    return {
      id: c.id,
      name: c.name,
      songs: { active: mine.filter((s) => !s.archived).length, archived: mine.filter((s) => s.archived).length },
      ownBytes: own,
      libraryBytes: audio.reduce((n, a) => n + bytes(`audio:${a}`), 0),
      sharedWith: [...shared].map(([id, v]) => ({ id, name: name.get(id) ?? '', ...v })).sort((a, b) => b.bytes - a.bytes),
    }
  })
  const counted = units.flatMap((u) => (cache.entries[u.id] ? [cache.entries[u.id].at] : []))
  return {
    at: now,
    countedAt: counted.length ? Math.min(...counted) : null,
    pending,
    failed,
    totalBytes: units.reduce((n, u) => n + bytes(u.id), 0),
    sharedBytes: [...usedBy].reduce((n, [a, who]) => n + (who.size > 1 ? bytes(`audio:${a}`) : 0), 0),
    churches: out,
  }
}
