/**
 * Queries for the platform admin's Health page. These look across churches (counts, names, ids), so they are
 * not in data.ts, whose every function is for one church; nothing here reads a church's songs or content.
 * Only /api/platform/* (platform.ts) and the error recorder (errors.ts) use them.
 */
import { asc, count, eq, lt, max, min, sql } from 'drizzle-orm'
import type { Db } from '../db/client.ts'
import { errorEvents, organizations, songs, users } from '../db/schema/index.ts'
/** Whether this user is a platform admin, read from the database (never from the session cache). */
export async function isPlatformAdmin(db: Db, userId: string): Promise<boolean> {
  const [row] = await db.select({ admin: users.platformAdmin }).from(users).where(eq(users.id, userId)).limit(1)
  return row?.admin === true
}
export async function deleteOldErrors(db: Db, cutoff: Date): Promise<void> {
  await db.delete(errorEvents).where(lt(errorEvents.createdAt, cutoff))
}
export interface ErrorGroup {
  kind: string
  route: string
  /** the church affected, when known (its name too while it still exists) */
  churchId: string | null
  churchName: string | null
  count: number
  first: string
  last: string
  status: number | null
  detail: string
}
/** Errors since `since`, one row per kind, route and church; the most recent first. */
export async function errorGroups(db: Db, since: Date, limit = 200): Promise<ErrorGroup[]> {
  const rows = await db
    .select({
      kind: errorEvents.kind,
      route: errorEvents.route,
      churchId: errorEvents.organizationId,
      churchName: organizations.name,
      count: count(),
      first: min(errorEvents.createdAt),
      last: max(errorEvents.createdAt),
      status: max(errorEvents.status),
      detail: max(errorEvents.detail),
    })
    .from(errorEvents)
    .leftJoin(organizations, eq(organizations.id, errorEvents.organizationId))
    .where(sql`${errorEvents.createdAt} >= ${since}`)
    .groupBy(errorEvents.kind, errorEvents.route, errorEvents.organizationId, organizations.name)
    .orderBy(sql`max(${errorEvents.createdAt}) desc`)
    .limit(limit)
  return rows.map((r) => ({
    kind: r.kind,
    route: r.route,
    churchId: r.churchId,
    churchName: r.churchName,
    count: r.count,
    first: r.first!.toISOString(),
    last: r.last!.toISOString(),
    status: r.status,
    detail: r.detail ?? '',
  }))
}
/** When the newest error since `since` happened, or null. */
export async function latestError(db: Db, since: Date): Promise<string | null> {
  const [row] = await db.select({ last: max(errorEvents.createdAt) }).from(errorEvents).where(sql`${errorEvents.createdAt} >= ${since}`)
  return row?.last ? row.last.toISOString() : null
}
export interface InventorySong {
  id: string
  churchId: string
  audioId: string | null
  hasStems: boolean
  archived: boolean
}
/** Every church and every song row (ids and flags only), for the storage count. */
export async function inventory(db: Db): Promise<{ churches: { id: string; name: string }[]; songs: InventorySong[] }> {
  const [churches, rows] = await Promise.all([
    db.select({ id: organizations.id, name: organizations.name }).from(organizations).orderBy(asc(organizations.name)),
    db.select({ id: songs.id, churchId: songs.organizationId, audioId: songs.audioId, hasStems: songs.hasStems, archivedAt: songs.archivedAt }).from(songs).orderBy(asc(songs.id)),
  ])
  return { churches, songs: rows.map((r) => ({ id: r.id, churchId: r.churchId, audioId: r.audioId, hasStems: r.hasStems, archived: r.archivedAt !== null })) }
}
