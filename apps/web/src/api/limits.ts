/**
 * Request limits for what strangers can reach: asking for a sign-in code and the join link routes. Better Auth limits its
 * own paths by address (auth-options.ts); these are the extra ones. Counters live in the `rate_limits` table (Better
 * Auth's, shared: in-memory counters would be per Worker instance). Windows are fixed: the first request starts one.
 *
 *   per person   otp:email:<sha256 of the address>   5 codes an hour, one a minute (every request counts, member or not,
 *                                                    so nothing shows who is a member)
 *   per day      otp:day:<UTC date>                  300 sign-in emails in all (a cost brake, not a security wall)
 *   join links   join:get:<ip>, join:start:<ip>, join:start:token:<sha256 of the secret>
 *
 * The address comes from Cloudflare's `cf-connecting-ip`; the Worker answers only on its own domain (no workers.dev), so a
 * client cannot send its own value. Addresses are shared (a church's Wi-Fi, a phone carrier), so per-address limits are loose.
 */
import { lt, sql } from 'drizzle-orm'
import { createMiddleware } from 'hono/factory'
import { rateLimits } from '../db/schema/index.ts'
import type { Db } from '../db/client.ts'
import { newId } from '../shared/ids.ts'
import { hashToken } from './data.ts'
import { fail, type AppEnv } from './tenant.ts'

const DAY_MS = 86_400_000
export const CODES_PER_HOUR = 5
export const CODE_GAP_SECONDS = 60
export const EMAILS_PER_DAY = 300

/** Counts one request against `key` in its fixed window; false once the window already holds `max`. */
export async function allow(db: Db, key: string, windowSeconds: number, max: number, now = Date.now()): Promise<boolean> {
  const expired = sql`${rateLimits.lastRequest} <= ${now - windowSeconds * 1000}`
  const [row] = await db
    .insert(rateLimits)
    .values({ id: newId('rateLimit'), key, count: 1, lastRequest: now })
    .onConflictDoUpdate({
      target: rateLimits.key,
      set: { count: sql`case when ${expired} then 1 else ${rateLimits.count} + 1 end`, lastRequest: sql`case when ${expired} then ${now} else ${rateLimits.lastRequest} end` },
    })
    .returning({ count: rateLimits.count })
  // counters older than two days are of no use to any window: tidy them now and then
  if (Math.random() < 0.01) await db.delete(rateLimits).where(lt(rateLimits.lastRequest, now - 2 * DAY_MS))
  return row.count <= max
}

/** May a code be sent to this address now? Counts the request whether or not the address is a member's. */
export async function mayRequestCode(db: Db, email: string, now = Date.now()): Promise<boolean> {
  const who = await hashToken(email.trim().toLowerCase())
  // a request inside the gap is dropped without using up the hour's allowance
  if (!(await allow(db, `otp:gap:${who}`, CODE_GAP_SECONDS, 1, now))) return false
  return allow(db, `otp:email:${who}`, 3600, CODES_PER_HOUR, now)
}

/** Is there room for one more sign-in email today (UTC)? */
export const mayEmailToday = (db: Db, now = Date.now()) => allow(db, `otp:day:${new Date(now).toISOString().slice(0, 10)}`, 2 * 86_400, EMAILS_PER_DAY, now)

/** 429 once this address has made `max` requests to `name` in the window. */
export const limit = (name: string, windowSeconds: number, max: number) =>
  createMiddleware<AppEnv>(async (c, next) => {
    const ip = c.req.header('cf-connecting-ip') ?? 'unknown'
    if (!(await allow(c.get('deps').db, `${name}:${ip}`, windowSeconds, max))) {
      c.header('Retry-After', String(windowSeconds))
      return fail(c, 429, 'Too many tries. Wait a few minutes and try again.')
    }
    await next()
  })
