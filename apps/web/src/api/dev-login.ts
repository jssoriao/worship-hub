/**
 * Local development only: who the "Sign in as" buttons sign in as.
 *
 *   GET  /api/dev/people    the churches in the database, with who holds each role
 *
 * Signing in is Better Auth's own `POST /api/auth/dev/sign-in` (dev-auth.ts), loaded only when `devLoginEnabled` holds:
 * the variable DEV_LOGIN is "on" (.dev.vars, or `pnpm dev:api --var DEV_LOGIN:on`) and APP_URL is a plain http address on
 * this machine (127.0.0.1 or localhost). Production has neither, so there every path here is a 404, the same as any
 * unknown path.
 */
import { asc, eq } from 'drizzle-orm'
import { Hono } from 'hono'
import { members, organizations, users } from '../db/schema/index.ts'
import { ROLE_NAMES } from '../shared/permissions.ts'
import type { Bindings } from './env.ts'
import { fail, type AppEnv } from './tenant.ts'
type DevEnv = Partial<Pick<Bindings, 'APP_URL' | 'BETTER_AUTH_SECRET'>> & { DEV_LOGIN?: string }
/** Whether this Worker may hand out sessions without a code: only on this machine, and only when asked to. */
export function devLoginEnabled(env: DevEnv | undefined): boolean {
  if (env?.DEV_LOGIN !== 'on' || !env.BETTER_AUTH_SECRET || !env.APP_URL) return false
  try {
    const url = new URL(env.APP_URL)
    return url.protocol === 'http:' && (url.hostname === '127.0.0.1' || url.hostname === 'localhost')
  } catch {
    return false
  }
}
export const devLogin = new Hono<AppEnv>({ strict: false })
  .use(async (c, next) => {
    if (!devLoginEnabled(c.env as unknown as DevEnv)) return fail(c, 404, 'not found')
    await next()
  })
  .get('/people', async (c) => {
    const db = c.get('deps').db
    const churches = await db.select({ id: organizations.id, name: organizations.name }).from(organizations).orderBy(asc(organizations.name))
    const rows = await db
      .select({ churchId: members.organizationId, role: members.role, name: users.name, email: users.email })
      .from(members)
      .innerJoin(users, eq(users.id, members.userId))
      .orderBy(asc(members.createdAt))
    return c.json({
      roles: [...ROLE_NAMES],
      churches: churches.map((ch) => ({
        id: ch.id,
        name: ch.name,
        // the person each role signs in as (the first one added), or null when the church has nobody with it yet
        people: Object.fromEntries(ROLE_NAMES.map((role) => [role, rows.find((r) => r.churchId === ch.id && r.role === role) ?? null])),
      })),
    })
  })
