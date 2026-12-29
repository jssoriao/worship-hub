import { beforeEach, describe, expect, it } from 'vitest'
import { betterAuth } from 'better-auth'
import { authOptions } from '../src/api/auth-options.ts'
import { mayRequestCode } from '../src/api/limits.ts'
import type { Db } from '../src/db/client.ts'
import { freshDb, seedChurch, seedMember, seedUser } from './helpers.ts'

/**
 * Better Auth end to end on the real migrations (snake_case columns, plural tables): an emailed code
 * signs a member in, the session lands in their church, and the session is found again by its cookie.
 */
const CHURCH = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
const EMAIL = 'singer@example.com'

let db: Db
let pg: Awaited<ReturnType<typeof freshDb>>['pg']
let sent: { email: string; code: string }[]
let tasks: Promise<unknown>[]

const makeAuth = () =>
  betterAuth(
    authOptions({
      baseURL: 'http://x.test',
      secret: 'x'.repeat(32),
      db,
      sendCode: (email, code) => sent.push({ email, code }),
      background: (task) => void tasks.push(task),
      mayRequestCode: (email) => mayRequestCode(db, email),
    }),
  )

beforeEach(async () => {
  ;({ pg, db } = await freshDb())
  sent = []
  tasks = []
  await seedChurch(pg, CHURCH, 'a')
  await seedUser(pg, 'singer', EMAIL)
  await seedMember(pg, CHURCH, 'singer', 'member')
})

describe('sign-in with an emailed code', () => {
  it('asking again within the minute makes no new code: the one already emailed still signs in', async () => {
    const auth = makeAuth()
    await auth.api.sendVerificationOTP({ body: { email: EMAIL, type: 'sign-in' } })
    // too soon: answered like any other, nothing emailed, and the code is not replaced
    expect(await auth.api.sendVerificationOTP({ body: { email: EMAIL, type: 'sign-in' } })).toEqual({ success: true })
    expect(sent).toHaveLength(1)
    const signIn = await auth.api.signInEmailOTP({ body: { email: EMAIL, otp: sent[0].code } })
    expect(signIn.user.email).toBe(EMAIL)
  })
  it('signs a member in, lands in their church, and finds the session by cookie', async () => {
    const auth = makeAuth()
    await auth.api.sendVerificationOTP({ body: { email: EMAIL, type: 'sign-in' } })
    expect(sent).toHaveLength(1)
    const signIn = await auth.api.signInEmailOTP({ body: { email: EMAIL, otp: sent[0].code }, returnHeaders: true })
    const cookie = signIn.headers
      .getSetCookie()
      .map((c) => c.split(';')[0])
      .join('; ')
    expect(cookie).toContain('worship-hub.session_token=')
    await Promise.all(tasks)

    const session = await auth.api.getSession({ headers: new Headers({ cookie }) })
    expect(session?.user.email).toBe(EMAIL)
    expect((session?.session as { activeOrganizationId?: string } | undefined)?.activeOrganizationId).toBe(CHURCH)
    const stored = await pg.query<{ user_id: string; active_organization_id: string }>('select user_id, active_organization_id from sessions')
    // the sign-in is recorded for the Members page
    expect((await pg.query<{ last_sign_in_at: Date | null }>('select last_sign_in_at from users where id = (select user_id from sessions limit 1)')).rows[0].last_sign_in_at).toBeInstanceOf(Date)
    expect(stored.rows).toEqual([{ user_id: 'singer', active_organization_id: CHURCH }])
    // Better Auth's rows get the app's ids (src/shared/ids.ts)
    const ids = await pg.query<{ id: string }>('select id from sessions union all select id from verifications')
    expect(ids.rows.length).toBeGreaterThan(0)
    for (const { id } of ids.rows) expect(id).toMatch(/^(sess|vrf)_[0-9a-z]{24}$/)
    // the code is stored hashed, never as sent
    const codes = await pg.query<{ value: string }>('select value from verifications')
    for (const row of codes.rows) expect(row.value).not.toContain(sent[0].code)
  })

  it('a wrong code does not sign in', async () => {
    const auth = makeAuth()
    await auth.api.sendVerificationOTP({ body: { email: EMAIL, type: 'sign-in' } })
    const wrong = sent[0].code === '000000' ? '111111' : '000000'
    await expect(auth.api.signInEmailOTP({ body: { email: EMAIL, otp: wrong } })).rejects.toThrow()
    expect((await pg.query('select 1 from sessions')).rows).toHaveLength(0)
  })

  it('a stranger cannot sign up with a code', async () => {
    const auth = makeAuth()
    await auth.api.sendVerificationOTP({ body: { email: 'stranger@example.com', type: 'sign-in' } })
    const code = sent.find((s) => s.email === 'stranger@example.com')?.code ?? '123456'
    await expect(auth.api.signInEmailOTP({ body: { email: 'stranger@example.com', otp: code } })).rejects.toThrow()
    expect((await pg.query(`select 1 from users where email = 'stranger@example.com'`)).rows).toHaveLength(0)
  })
})
describe('bearer token for native apps', () => {
  const signIn = async (auth: ReturnType<typeof makeAuth>) => {
    await auth.api.sendVerificationOTP({ body: { email: EMAIL, type: 'sign-in' } })
    const res = await auth.handler(
      new Request('http://x.test/api/auth/sign-in/email-otp', { method: 'POST', headers: { 'content-type': 'application/json', origin: 'http://x.test' }, body: JSON.stringify({ email: EMAIL, otp: sent[0].code }) }),
    )
    expect(res.status).toBe(200)
    await Promise.all(tasks)
    return res
  }
  it('sign-in hands out a token that stands for the session, next to the cookie', async () => {
    const auth = makeAuth()
    const res = await signIn(auth)
    const token = res.headers.get('set-auth-token')
    expect(token).toMatch(/^[\w-]+\.[\w%+/=-]+$/)
    expect(res.headers.getSetCookie().join(';')).toContain('worship-hub.session_token=')
    const session = await auth.api.getSession({ headers: new Headers({ authorization: `Bearer ${token}` }) })
    expect(session?.user.email).toBe(EMAIL)
    expect((session?.session as { activeOrganizationId?: string } | undefined)?.activeOrganizationId).toBe(CHURCH)
    // the same session as the cookie's: one row
    expect((await pg.query('select id from sessions')).rows).toHaveLength(1)
  })
  it('refuses a token without its signature, a wrong one, and none', async () => {
    const auth = makeAuth()
    const token = (await signIn(auth)).headers.get('set-auth-token')!
    const bare = (await pg.query<{ token: string }>('select token from sessions')).rows[0].token
    for (const bad of [bare, `${bare}.AAAA`, token.slice(0, -4) + 'AAAA', 'nonsense']) {
      expect(await auth.api.getSession({ headers: new Headers({ authorization: `Bearer ${bad}` }) })).toBeNull()
    }
    expect(await auth.api.getSession({ headers: new Headers() })).toBeNull()
  })
  it('sign-out with the token ends the session', async () => {
    const auth = makeAuth()
    const token = (await signIn(auth)).headers.get('set-auth-token')!
    const out = await auth.handler(new Request('http://x.test/api/auth/sign-out', { method: 'POST', headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json', origin: 'http://x.test' }, body: '{}' }))
    expect(out.status).toBe(200)
    expect(await auth.api.getSession({ headers: new Headers({ authorization: `Bearer ${token}` }) })).toBeNull()
    expect((await pg.query('select id from sessions')).rows).toHaveLength(0)
  })
})
