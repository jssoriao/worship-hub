import { betterAuth } from 'better-auth'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { authOptions } from '../src/api/auth-options.ts'
import type { PGlite } from '@electric-sql/pglite'
import { createApp } from '../src/api/app.ts'
import { devLoginEnabled } from '../src/api/dev-login.ts'
import { Memo } from '../src/api/data.ts'
import type { Db } from '../src/db/client.ts'
import { fakeAuth } from './app.ts'
import { freshDb, seedChurch, seedMember, seedUser } from './helpers.ts'
const SECRET = 'test-secret-for-dev-login-0123456789'
const noCtx = { waitUntil: () => {}, passThroughOnException: () => {}, props: {} } as unknown as ExecutionContext
describe('dev sign-in (local development only)', () => {
  let pg: PGlite
  let db: Db
  beforeEach(async () => {
    ;({ pg, db } = await freshDb())
    await seedChurch(pg, 'org_dev000000000000000000000a', 'dev-church')
    await seedUser(pg, 'user_owner0000000000000000000a', 'owner@example.com')
    await seedMember(pg, 'org_dev000000000000000000000a', 'user_owner0000000000000000000a', 'owner')
  })
  afterEach(async () => pg.close())
  const app = createApp(async (_c, run) => run({ db, memo: new Memo(), auth: fakeAuth, authHandler: async () => new Response('auth'), requestCode: async () => {} }))
  const req = (path: string, env: Record<string, string>, init: RequestInit = {}) =>
    app.request(`http://127.0.0.1:8787${path}`, { ...init, headers: { 'Content-Type': 'application/json', ...(init.headers as Record<string, string>) } }, env, noCtx)
  const on = { DEV_LOGIN: 'on', APP_URL: 'http://127.0.0.1:8787', BETTER_AUTH_SECRET: SECRET }
  it('is off unless DEV_LOGIN is on, the app address is plain http on this machine, and there is a secret', () => {
    expect(devLoginEnabled(on)).toBe(true)
    expect(devLoginEnabled({ ...on, APP_URL: 'http://localhost:5173' })).toBe(true)
    expect(devLoginEnabled({ ...on, DEV_LOGIN: undefined as never })).toBe(false)
    expect(devLoginEnabled({ ...on, DEV_LOGIN: 'true' })).toBe(false)
    expect(devLoginEnabled({ ...on, APP_URL: 'https://worship.example.org' })).toBe(false)
    expect(devLoginEnabled({ ...on, APP_URL: 'http://worship.example.org' })).toBe(false)
    expect(devLoginEnabled({ ...on, BETTER_AUTH_SECRET: '' })).toBe(false)
    expect(devLoginEnabled(undefined)).toBe(false)
  })
  it('answers 404, as an unknown path, where it is off', async () => {
    const prod = { APP_URL: 'https://worship.example.org', BETTER_AUTH_SECRET: SECRET }
    expect((await req('/api/dev/people', prod)).status).toBe(404)
    expect((await req('/api/dev/people', { ...prod, DEV_LOGIN: 'on' })).status).toBe(404)
  })
  it('lists who each role signs in as', async () => {
    const res = await req('/api/dev/people', on)
    expect(res.status).toBe(200)
    const body = (await res.json()) as { churches: { id: string; people: Record<string, { email: string } | null> }[] }
    expect(body.churches[0].people.owner?.email).toBe('owner@example.com')
    expect(body.churches[0].people.editor).toBeNull()
  })
})

describe('POST /api/auth/dev/sign-in (Better Auth plugin, local development only)', () => {
  let pg: PGlite
  let db: Db
  const CHURCH = 'org_dev000000000000000000000a'
  const OTHER = 'org_dev000000000000000000000b'
  beforeEach(async () => {
    ;({ pg, db } = await freshDb())
    await seedChurch(pg, CHURCH, 'dev-church')
    await seedChurch(pg, OTHER, 'other')
    await seedUser(pg, 'user_owner0000000000000000000a', 'owner@example.com')
    // the owner is in OTHER first, so the church asked for must win over "the earliest church"
    await seedMember(pg, OTHER, 'user_owner0000000000000000000a', 'member')
    await seedMember(pg, CHURCH, 'user_owner0000000000000000000a', 'owner')
  })
  afterEach(async () => pg.close())
  const makeAuth = (devSignIn: boolean) =>
    betterAuth(authOptions({ baseURL: 'http://127.0.0.1:8787', secret: SECRET, db, sendCode: () => {}, background: () => {}, devSignIn }))
  const signIn = (auth: ReturnType<typeof makeAuth>, body: unknown) =>
    auth.handler(new Request('http://127.0.0.1:8787/api/auth/dev/sign-in', { method: 'POST', headers: { 'content-type': 'application/json', origin: 'http://127.0.0.1:8787' }, body: JSON.stringify(body) }))
  it('does not exist without the plugin (production): 404', async () => {
    expect((await signIn(makeAuth(false), { churchId: CHURCH, role: 'owner' })).status).toBe(404)
  })
  it('signs in as the owner, in that church: the cookie for the web app and the token for native apps, both taken by Better Auth', async () => {
    const auth = makeAuth(true)
    const res = await signIn(auth, { churchId: CHURCH, role: 'owner' })
    expect(res.status).toBe(200)
    const cookie = res.headers
      .getSetCookie()
      .map((c) => c.split(';')[0])
      .join('; ')
    expect(cookie).toContain('worship-hub.session_token=')
    const viaCookie = await auth.api.getSession({ headers: new Headers({ cookie }) })
    expect(viaCookie?.user.email).toBe('owner@example.com')
    expect((viaCookie?.session as { activeOrganizationId?: string } | undefined)?.activeOrganizationId).toBe(CHURCH)
    const token = res.headers.get('set-auth-token')!
    expect((await auth.api.getSession({ headers: new Headers({ authorization: `Bearer ${token}` }) }))?.user.email).toBe('owner@example.com')
    // recorded like any sign-in (the Members page)
    expect((await pg.query<{ last_sign_in_at: Date | null }>("select last_sign_in_at from users where id = 'user_owner0000000000000000000a'")).rows[0].last_sign_in_at).toBeInstanceOf(Date)
  })
  it('adds a test person for a role nobody has yet, once', async () => {
    const auth = makeAuth(true)
    expect((await signIn(auth, { churchId: CHURCH, role: 'editor' })).status).toBe(200)
    expect((await signIn(auth, { churchId: CHURCH, role: 'editor' })).status).toBe(200)
    const rows = await pg.query<{ email: string; role: string }>("select u.email, m.role from members m join users u on u.id = m.user_id where m.role = 'editor'")
    expect(rows.rows).toEqual([{ email: 'editor.dev@example.test', role: 'editor' }])
  })
  it('refuses an unknown role or church', async () => {
    const auth = makeAuth(true)
    expect((await signIn(auth, { churchId: CHURCH, role: 'boss' })).status).toBe(400)
    expect((await signIn(auth, { churchId: 'org_nope00000000000000000000a', role: 'owner' })).status).toBe(404)
  })
})
