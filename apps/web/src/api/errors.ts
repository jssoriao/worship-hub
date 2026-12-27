/**
 * Unexpected errors: each one is logged as one structured console line (Workers Logs) and, when the database
 * is likely to be there, kept as one short row in `error_events` for the platform admin's Health page.
 *
 * What is kept is deliberately little: the kind, the route with ids and tokens replaced, the status, the
 * church, and the error's class and code. Never its message (a database error can carry a query with
 * values, a mail error an address), never a person, a request body or a secret.
 *
 * Recording must not hurt the request it came from: the row is written after the answer is built (the
 * Worker holds the database pool open for it, see `Deps.defer`), a failure is only logged (and never
 * recorded again), a database that is unreachable is only logged (a write would fail the same way), and an
 * isolate writes at most STORM_LIMIT rows a minute so a broken dependency cannot turn every request into a write.
 */
import { errorEvents } from '../db/schema/index.ts'
import { deleteOldErrors } from './platform-data.ts'
import type { Db } from './data.ts'
export const ERROR_KINDS = ['mail', 'database', 'storage', 'other'] as const
export type ErrorKind = (typeof ERROR_KINDS)[number]
/** Rows older than this are deleted (when errors are listed and when one is recorded). */
export const ERROR_KEEP_DAYS = 30
const STORM_LIMIT = 20
const WRITE_TIMEOUT_MS = 3000
export interface ErrorInfo {
  kind: ErrorKind
  route: string
  status: number | null
  organizationId: string | null
  detail: string
}
const DB_CODE = /^(08|57P0|53300|53400|XX)/
/** Which kind of failure this is, from the error itself. The message is only read here, never kept. */
export function classify(error: unknown): ErrorKind {
  // Drizzle wraps a driver's error and keeps it as `cause`; look at both
  const chain = [error, (error as { cause?: unknown } | null)?.cause]
  for (const item of chain) {
    const e = item as { name?: unknown; code?: unknown; message?: unknown } | null
    const name = typeof e?.name === 'string' ? e.name : ''
    const code = typeof e?.code === 'string' ? e.code : ''
    const message = typeof e?.message === 'string' ? e.message : ''
    if (DB_CODE.test(code) || /^(ECONNREFUSED|ECONNRESET|ENOTFOUND|ETIMEDOUT|EPIPE|UND_ERR)/.test(code)) return 'database'
    if (/^Neon/.test(name) || /connection terminated|connect(ion)? (timeout|refused)|server closed the connection|websocket|pool is (closed|ended)|too many (clients|connections)/i.test(message)) return 'database'
  }
  for (const item of chain) {
    const e = item as { name?: unknown; message?: unknown } | null
    if (/\bR2\b/.test(typeof e?.message === 'string' ? e.message : '') || /\bR2\b/.test(typeof e?.name === 'string' ? e.name : '')) return 'storage'
  }
  return 'other'
}
/** The class and code of an error as a few safe characters, for example "NeonDbError 08006". */
export function detailOf(error: unknown): string {
  // a wrapped driver error says more than the wrapper
  const inner = (error as { cause?: unknown } | null)?.cause
  const e = (inner && typeof inner === 'object' && 'code' in inner ? inner : error) as { name?: unknown; code?: unknown } | null
  const part = (v: unknown) => (typeof v === 'string' ? v.replace(/[^A-Za-z0-9_.-]/g, '').slice(0, 30) : '')
  return [part(e?.name), part(e?.code)].filter(Boolean).join(' ')
}
/** "GET /api/songs/:id/stems/manifest.json": anything id-shaped or long (ids, join secrets) is replaced, the rest is capped. */
export function routeOf(method: string, pathname: string): string {
  const parts = pathname
    .split('/')
    .slice(0, 12)
    .map((s) => {
      let part = s
      try {
        part = decodeURIComponent(s)
      } catch {
        // as written
      }
      return /^[A-Za-z0-9]+_[0-9a-z]{24}$/.test(part) || /^[A-Za-z0-9_-]{20,}$/.test(part) ? ':id' : s.slice(0, 60)
    })
  return `${method.toUpperCase().slice(0, 8)} ${parts.join('/')}`.slice(0, 160)
}
export function describeError(error: unknown, request: { method: string; path: string }, extra: { kind?: ErrorKind; status?: number; organizationId?: string | null } = {}): ErrorInfo {
  return {
    kind: extra.kind ?? classify(error),
    route: routeOf(request.method, request.path),
    status: extra.status ?? null,
    organizationId: extra.organizationId ?? null,
    detail: detailOf(error),
  }
}
let windowStart = 0
let written = 0
/** True while this isolate may still write a row in this minute. */
function mayWrite(now: number): boolean {
  if (now - windowStart > 60_000) {
    windowStart = now
    written = 0
  }
  return written++ < STORM_LIMIT
}
/** Test hook: forget the isolate's count. */
export const resetStorm = () => {
  windowStart = 0
  written = 0
}
/** `work`, or a rejection after `ms` (the timer is cleared either way). */
function within<T>(work: Promise<T>, ms: number): Promise<T> {
  let timer: ReturnType<typeof setTimeout> | undefined
  const late = new Promise<never>((_, reject) => {
    timer = setTimeout(() => reject(new Error('timed out')), ms)
  })
  return Promise.race([work, late]).finally(() => clearTimeout(timer))
}
/**
 * Logs the error (always) and returns the work that keeps it, if it is to be kept: the caller hands that to `defer`.
 * Never throws, and the returned promise never rejects.
 */
export function recordError(db: Db | undefined, info: ErrorInfo, now: number = Date.now()): Promise<void> | undefined {
  try {
    // one structured line for Workers Logs; the same few fields as the row
    console.error(JSON.stringify({ event: 'error', ...info }))
    if (!db || info.kind === 'database' || !mayWrite(now)) return undefined
    const cutoff = new Date(now - ERROR_KEEP_DAYS * 86_400_000)
    const write = (async () => {
      await db.insert(errorEvents).values({ ...info, createdAt: new Date(now) })
      await deleteOldErrors(db, cutoff)
    })()
    // a failed write is logged here, once, and is never recorded in turn
    return within(write, WRITE_TIMEOUT_MS).then(
      () => undefined,
      (error: unknown) => console.error(JSON.stringify({ event: 'error-record-failed', reason: detailOf(error) || 'unknown' })),
    )
  } catch {
    return undefined
  }
}
