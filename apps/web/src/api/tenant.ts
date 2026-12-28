/**
 * Who is asking, and for which church, as Hono middleware. The session says who and which church is
 * active; the role is ALWAYS read from the `members` table (not from a cookie), so removing a member or
 * changing a role applies within the memo TTL (30 s) instead of the 5 minute cookie cache.
 */
import type { Context } from 'hono'
import { createMiddleware } from 'hono/factory'
import type { ContentfulStatusCode } from 'hono/utils/http-status'
import { isId } from '../shared/ids.ts'
import { can, type Request as Permission, type Role } from '../shared/permissions.ts'
import { memberRole, songBelongs, touchMember, type Db, type Memo } from './data.ts'
import { isPlatformAdmin } from './platform-data.ts'
import type { Bindings } from './env.ts'
export interface Tenant {
  user: { id: string; name: string; email: string }
  orgId: string
  role: Role
  platformAdmin: boolean
}
export interface SessionSource {
  api: {
    getSession(args: { headers: Headers; returnHeaders: true }): Promise<{
      headers: Headers
      response: { session: { activeOrganizationId?: string | null }; user: { id: string; name?: string; email?: string; platformAdmin?: boolean } } | null
    }>
  }
}
/** What a request works with. The Worker builds these per request (index.ts); tests pass PGlite and fakes. */
export interface Deps {
  db: Db
  auth: SessionSource
  memo: Memo
  /** Better Auth's own handler, for /api/auth/* */
  authHandler: (request: Request) => Promise<Response>
  /** Starts a sign-in code for this address, as Better Auth's own endpoint does but without the web page's Turnstile check (signin.ts). */
  requestCode: (email: string) => Promise<void>
  /** Keeps work (an error row) running after the answer is sent, while the request's database stays open; without it the work just starts. */
  defer?: (work: Promise<unknown>) => void
}
export type AppEnv = {
  Bindings: Pick<Bindings, 'FILES'>
  Variables: { deps: Deps; tenant: Tenant; song: { audioId: string | null } }
}
/** An error answer, always JSON `{ error }`; `error` is shown to people, so it is written for them. */
// generic, so the typed client sees the exact status and keeps errors out of the ok answer's type
export const fail = <S extends ContentfulStatusCode>(c: Context, status: S, error: string) => c.json({ error }, status)
/**
 * 401 no session, 409 no active church (the app then picks one), 403 not a member of the active church.
 * A refreshed session cookie from the check is added to whatever the route answers.
 */
export const church = createMiddleware<AppEnv>(async (c, next) => {
  const { auth, db, memo } = c.get('deps')
  const session = await auth.api.getSession({ headers: c.req.raw.headers, returnHeaders: true })
  if (!session.response) return c.json({ error: 'unauthorized' }, 401)
  const { user, session: s } = session.response
  const orgId = s.activeOrganizationId
  if (!orgId) return c.json({ error: 'no-active-church' }, 409)
  const role = await memberRole(db, user.id, orgId, memo)
  if (!role) return c.json({ error: 'forbidden' }, 403)
  c.set('tenant', { user: { id: user.id, name: user.name ?? '', email: user.email ?? '' }, orgId, role, platformAdmin: user.platformAdmin === true })
  await next()
  // last active, for the Members page; after the answer is built, and never fails the request
  await touchMember(db, orgId, user.id, memo).catch((error: unknown) => console.error('touchMember failed:', error instanceof Error ? error.message : 'unknown error'))
  for (const cookie of session.headers.getSetCookie()) c.res.headers.append('Set-Cookie', cookie)
})
/**
 * The one check for everything under /api/platform/*: the person must be a platform admin. The session says who;
 * `users.platform_admin` is read from the database on every request (not from the session cookie's 5 minute cache),
 * so taking the right away applies at once. Anyone else, signed in or not, gets the 404 of an unknown path.
 * It is not a church check: a platform admin gets nothing of any church's songs or data from it.
 */
export const platformAdmin = createMiddleware<AppEnv>(async (c, next) => {
  const { auth, db } = c.get('deps')
  const session = await auth.api.getSession({ headers: c.req.raw.headers, returnHeaders: true })
  if (!session.response || !(await isPlatformAdmin(db, session.response.user.id))) return fail(c, 404, 'not found')
  await next()
})
/** Writes only come from the app's own origin. */
export const sameOrigin = createMiddleware<AppEnv>(async (c, next) => {
  const origin = c.req.header('Origin')
  if (c.req.method !== 'GET' && c.req.method !== 'HEAD' && origin && origin !== new URL(c.req.url).origin) return fail(c, 403, 'forbidden')
  await next()
})
/** The one place a request is checked against a permission. */
export const allowed = (tenant: Pick<Tenant, 'role'>, permission: Permission) => can(tenant.role, permission)
/** Refuses the request unless the member's role has `permission`. */
export const need = (permission: Permission) =>
  createMiddleware<AppEnv>(async (c, next) => {
    if (!allowed(c.get('tenant'), permission)) return fail(c, 403, 'forbidden')
    await next()
  })
/** The song in the path must belong to the active church before anything else happens with its id. */
export const songOwned = createMiddleware<AppEnv>(async (c, next) => {
  const songId = c.req.param('songId')
  const { db, memo } = c.get('deps')
  const song = isId('song', songId) ? await songBelongs(db, c.get('tenant').orgId, songId, memo) : null
  if (!song) return fail(c, 404, 'not found')
  c.set('song', song)
  await next()
})
/**
 * The Better Auth endpoints (below /api/auth) the apps use, and the only ones that are open. Better Auth has about 55: password
 * sign-in, sessions listing (which shows session tokens), user updates and more. They stay unreachable until one is needed here
 * and a test (test/worker.test.ts) lists every endpoint it has, so a new plugin cannot open anything by itself.
 */
export const AUTH_PATHS = [
  '/ok',
  '/get-session',
  '/sign-out',
  '/email-otp/send-verification-otp',
  '/sign-in/email-otp',
  '/organization/set-active',
  '/organization/list',
  '/organization/get-active-member',
  '/organization/get-active-member-role',
  '/organization/has-permission',
] as const
/** Open too, but they exist only where their plugin is loaded: local development (dev-auth.ts). Elsewhere Better Auth answers 404. */
export const DEV_AUTH_PATHS = ['/dev/sign-in'] as const
const AUTH_ALLOWED: ReadonlySet<string> = new Set([...AUTH_PATHS, ...DEV_AUTH_PATHS].map((p) => `/api/auth${p}`))
/** True only for the endpoints in AUTH_PATHS. Anything else (other casing, doubled or encoded slashes included) is closed. */
export function authPathAllowed(pathname: string): boolean {
  const path = pathname.toLowerCase().replace(/\/{2,}/g, '/').replace(/\/+$/, '')
  return AUTH_ALLOWED.has(path)
}
