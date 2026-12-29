// Request limits for strangers: asking for a sign-in code, and the join link routes (src/api/limits.ts).
import { beforeEach, describe, expect, it } from 'vitest'
import { Memo } from '../src/api/data.ts'
import { allow, CODES_PER_HOUR, EMAILS_PER_DAY, mayEmailToday, mayRequestCode } from '../src/api/limits.ts'
import type { Db } from '../src/db/client.ts'
import { testApp } from './app.ts'
import { freshDb, seedChurch, seedMember, seedUser } from './helpers.ts'

const A = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
let db: Db
let pg: Awaited<ReturnType<typeof freshDb>>['pg']
const app = testApp(() => ({ db, memo: new Memo() }))
const T0 = Date.parse('2031-03-02T10:00:00Z')

beforeEach(async () => {
  ;({ pg, db } = await freshDb())
  app.codes.length = 0
})

describe('allow', () => {
  it('lets `max` requests through in a window, then refuses until the window is over', async () => {
    expect(await allow(db, 'k', 60, 2, T0)).toBe(true)
    expect(await allow(db, 'k', 60, 2, T0 + 1000)).toBe(true)
    expect(await allow(db, 'k', 60, 2, T0 + 2000)).toBe(false)
    expect(await allow(db, 'k', 60, 2, T0 + 59_000)).toBe(false)
    // the window began with the first request
    expect(await allow(db, 'k', 60, 2, T0 + 60_000)).toBe(true)
    expect(await allow(db, 'k', 60, 2, T0 + 61_000)).toBe(true)
    expect(await allow(db, 'k', 60, 2, T0 + 62_000)).toBe(false)
  })
  it('counts each key on its own', async () => {
    expect(await allow(db, 'a', 60, 1, T0)).toBe(true)
    expect(await allow(db, 'b', 60, 1, T0)).toBe(true)
    expect(await allow(db, 'a', 60, 1, T0)).toBe(false)
  })
})

describe('sign-in codes', () => {
  it('allows one a minute and five an hour for an address, in any spelling', async () => {
    expect(await mayRequestCode(db, 'Singer@Example.com', T0)).toBe(true)
    expect(await mayRequestCode(db, ' singer@example.com ', T0 + 10_000)).toBe(false)
    for (let i = 1; i < CODES_PER_HOUR; i++) expect(await mayRequestCode(db, 'singer@example.com', T0 + i * 61_000)).toBe(true)
    expect(await mayRequestCode(db, 'singer@example.com', T0 + CODES_PER_HOUR * 61_000)).toBe(false)
    expect(await mayRequestCode(db, 'singer@example.com', T0 + 3_700_000)).toBe(true)
  })
  it('keeps other addresses apart, and stores no address', async () => {
    expect(await mayRequestCode(db, 'a@example.com', T0)).toBe(true)
    expect(await mayRequestCode(db, 'b@example.com', T0)).toBe(true)
    const keys = (await pg.query<{ key: string }>('select key from rate_limits')).rows.map((r) => r.key)
    expect(keys.length).toBeGreaterThan(0)
    for (const key of keys) expect(key).not.toContain('example.com')
  })
  it('caps the emails sent in a day, and starts again the next day', async () => {
    for (let i = 0; i < EMAILS_PER_DAY; i++) expect(await mayEmailToday(db, T0 + i)).toBe(true)
    expect(await mayEmailToday(db, T0 + 5000)).toBe(false)
    expect(await mayEmailToday(db, T0 + 86_400_000)).toBe(true)
  })
})

describe('join link routes', () => {
  const join = (token: string, method = 'GET', step = '', body?: unknown, ip = '203.0.113.7') =>
    app.call(`/api/join/${token}${step}`, null, { method, headers: { 'cf-connecting-ip': ip }, ...(body === undefined ? {} : { body: JSON.stringify(body) }) })
  const TOKEN = 'a'.repeat(32)
  beforeEach(async () => {
    await seedChurch(pg, A, 'a')
    await seedUser(pg, 'owner')
    await seedMember(pg, A, 'owner', 'owner')
  })
  it('answers 429 with Retry-After once an address looks up links too often, and only for that address', async () => {
    for (let i = 0; i < 30; i++) expect((await join(TOKEN)).status).toBe(404)
    const limited = await join(TOKEN)
    expect(limited.status).toBe(429)
    expect(limited.headers.get('Retry-After')).toBe('60')
    expect(((await limited.json()) as { error: string }).error).toMatch(/too many/i)
    expect((await join(TOKEN, 'GET', '', undefined, '203.0.113.8')).status).toBe(404)
  })
  it('limits starting a join by address and by link', async () => {
    for (let i = 0; i < 10; i++) expect((await join(TOKEN, 'POST', '/start', { email: `p${i}@example.com` })).status).toBe(404)
    expect((await join(TOKEN, 'POST', '/start', { email: 'x@example.com' })).status).toBe(429)
    // another address can still start, until the link's own 20 an hour are used
    let used = 10
    for (let ip = 1; used < 20; ip++) for (let i = 0; i < 10 && used < 20; i++, used++) expect((await join(TOKEN, 'POST', '/start', { email: `q${used}@example.com` }, `198.51.100.${ip}`)).status).toBe(404)
    expect((await join(TOKEN, 'POST', '/start', { email: 'late@example.com' }, '198.51.100.99')).status).toBe(429)
  })
})

describe('POST /api/auth/email-otp/send-verification-otp (the web page)', () => {
  const ask = (email: string) => app.call('/api/auth/email-otp/send-verification-otp', null, { method: 'POST', body: JSON.stringify({ email, type: 'sign-in' }) })
  it('reaches Better Auth once a minute per address; the rest are answered without making a code', async () => {
    expect(await (await ask('singer@example.com')).text()).toBe('auth')
    const again = await ask('singer@example.com')
    expect(again.status).toBe(200)
    expect(await again.json()).toEqual({ success: true })
    // another address is not held up
    expect(await (await ask('other@example.com')).text()).toBe('auth')
  })
})
describe('POST /api/auth/app/request-code', () => {
  const ask = (email: unknown, ip = '203.0.113.9', who: string | null = null) =>
    app.call('/api/auth/app/request-code', who, { method: 'POST', headers: { 'cf-connecting-ip': ip }, body: JSON.stringify({ email }) })
  it('asks for a code and answers the same for anybody, signed in or not', async () => {
    const res = await ask(' Singer@Example.com ')
    expect(res.status).toBe(200)
    expect(await res.json()).toEqual({ success: true })
    expect(app.codes).toEqual(['singer@example.com'])
  })
  it('makes no new code for a request inside the minute, so the code already emailed keeps working', async () => {
    await ask('singer@example.com')
    await ask('singer@example.com')
    await ask(' Singer@Example.com ')
    expect(app.codes).toEqual(['singer@example.com'])
  })
  it('refuses what is not an address', async () => {
    expect((await ask('nope')).status).toBe(400)
    expect((await ask(42)).status).toBe(400)
    expect(app.codes).toEqual([])
  })
  it('limits a network address to 30 requests in 10 minutes', async () => {
    for (let i = 0; i < 30; i++) expect((await ask(`p${i}@example.com`)).status).toBe(200)
    const limited = await ask('p31@example.com')
    expect(limited.status).toBe(429)
    expect(limited.headers.get('Retry-After')).toBe('600')
    expect((await ask('other@example.com', '203.0.113.10')).status).toBe(200)
  })
  it('is POST only', async () => {
    expect((await app.call('/api/auth/app/request-code', null, { method: 'GET' })).status).toBe(405)
  })
})
