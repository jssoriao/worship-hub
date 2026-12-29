/**
 * The API as one Hono app. Only these paths reach the Worker (see run_worker_first in wrangler.jsonc);
 * the PWA itself is answered by the static assets layer.
 *
 *   /api/auth/app/*        asking for a sign-in code without the web page's Turnstile check (signin.ts)
 *   /api/auth/*            Better Auth (emailed sign-in code, sessions, churches the person belongs to)
 *   /api/church/members/*  the active church's people (members.ts)
 *   /api/church/links/*    the active church's join links (links.ts)
 *   /api/church/services/* the active church's services and setlists (services.ts)
 *   /api/church/ai/*       the church's Music.AI credits (ai.ts)
 *   /api/platform/*        the platform admin's Health page: errors and storage (platform.ts; 404 for everyone else)
 *   /api/join/*            joining a church through a link, signed out or in (join.ts)
 *   /api/dev/*             local development only: who "Sign in as" signs in as (dev-login.ts; signing in: dev-auth.ts; 404 elsewhere)
 *   /api/songs/*           the active church's songs (songs.ts) and their files in R2 (files.ts)
 *
 * `provide` gives each request its database, session source and Better Auth handler: the Worker
 * opens a pool per request (index.ts); tests pass PGlite and fakes.
 */
import { Hono, type Context } from 'hono'
import { HTTPException } from 'hono/http-exception'
import { ai } from './ai.ts'
import { devLogin } from './dev-login.ts'
import { describeError, recordError } from './errors.ts'
import { join } from './join.ts'
import { links } from './links.ts'
import { members } from './members.ts'
import { platform } from './platform.ts'
import { servicesApp } from './services.ts'
import { mayRequestCode } from './limits.ts'
import { appSignIn } from './signin.ts'
import { songs } from './songs.ts'
import { authPathAllowed, fail, platformAdmin, type AppEnv, type Deps, type Tenant } from './tenant.ts'
export type Provide = (c: Context<AppEnv>, run: (deps: Deps) => Promise<void>) => Promise<void>
export function createApp(provide: Provide) {
  return (
    new Hono<AppEnv>({ strict: false })
      .use(async (c, next) => {
        await provide(c, async (deps) => {
          c.set('deps', deps)
          await next()
        })
        // nothing the API answers is for shared caches, unless a route says otherwise (files do)
        if (!c.res.headers.has('Cache-Control')) c.res.headers.set('Cache-Control', 'no-store')
      })
      // before the catch-all below, which would answer it
      .route('/api/auth/app', appSignIn)
      // the web page's code request: the address's limits come first, as for the apps (signin.ts). A new code replaces the
      // one already emailed, so a request that will not be emailed is answered here and never reaches Better Auth.
      .use('/api/auth/email-otp/send-verification-otp', async (c, next) => {
        if (c.req.method !== 'POST') return next()
        const body = (await c.req.raw
          .clone()
          .json()
          .catch(() => null)) as { email?: unknown } | null
        if (typeof body?.email === 'string' && !(await mayRequestCode(c.get('deps').db, body.email))) return c.json({ success: true })
        await next()
      })
      // churches and members are made with the CLI; the organization plugin's other endpoints stay closed
      .on(['GET', 'POST'], '/api/auth/*', async (c) => (authPathAllowed(c.req.path) ? await c.get('deps').authHandler(c.req.raw) : c.json({ error: 'not found' }, 404)))
      .route('/api/church/members', members)
      .route('/api/church/links', links)
      .route('/api/church/services', servicesApp)
      .route('/api/church/ai', ai)
      // the one platform-admin check for the whole area, before any of its routes
      .use('/api/platform/*', platformAdmin)
      .route('/api/platform', platform)
      .route('/api/join', join)
      .route('/api/dev', devLogin)
      .route('/api/songs', songs)
      .notFound((c) => fail(c, 404, 'not found'))
      .onError((error, c) => {
        // malformed JSON bodies and the like are the caller's doing, not ours
        if (error instanceof HTTPException && error.status < 500) return fail(c, error.status, error.message || 'Bad Request')
        // anything else is unexpected: logged and kept without personal data (errors.ts); never fails the answer
        try {
          const deps = c.var.deps as Deps | undefined
          const info = describeError(error, { method: c.req.method, path: c.req.path }, { status: error instanceof HTTPException ? error.status : 500, organizationId: (c.var.tenant as Tenant | undefined)?.orgId })
          const work = recordError(deps?.db, info)
          // the Worker keeps its database open for the work; without a `defer` (tests, scripts) it just runs
          if (work && deps?.defer) deps.defer(work)
        } catch {
          // recording is best effort
        }
        if (error instanceof HTTPException) return fail(c, error.status, error.message || 'Something went wrong')
        return fail(c, 500, 'Something went wrong')
      })
  )
}
/** The API's routes and types, for the typed client (hono/client). */
export type AppType = ReturnType<typeof createApp>
