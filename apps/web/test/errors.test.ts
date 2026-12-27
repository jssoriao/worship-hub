import { describe, expect, it } from 'vitest'
import { classify, describeError, detailOf, routeOf } from '../src/api/errors.ts'
const S1 = 'song_aaaaaaaaaaaaaaaaaaaaaaa1'
describe('describing errors', () => {
  it('replaces ids and tokens in the route', () => {
    expect(routeOf('get', `/api/songs/${S1}/stems/standard/lead_vocals.mp3`)).toBe('GET /api/songs/:id/stems/standard/lead_vocals.mp3')
    expect(routeOf('POST', '/api/join/abcdefghijklmnopqrstuvwxyz123456')).toBe('POST /api/join/:id')
    expect(routeOf('GET', '/api/songs/%E0%A4%A')).toBe('GET /api/songs/%E0%A4%A')
    expect(routeOf('GET', `/${'a/'.repeat(30)}`).split('/').length).toBeLessThanOrEqual(13)
  })
  it('sorts failures into mail, database, storage and other, looking through a wrapper', () => {
    expect(classify(Object.assign(new Error('Failed query: select ... params: a@b.c'), { cause: Object.assign(new Error('x'), { code: '08006' }) }))).toBe('database')
    expect(classify(Object.assign(new Error('connect ECONNREFUSED'), { code: 'ECONNREFUSED' }))).toBe('database')
    expect(classify(new Error('R2 PUT failed (10043)'))).toBe('storage')
    expect(classify(new Error('boom'))).toBe('other')
    expect(classify('weird')).toBe('other')
    expect(describeError(Object.assign(new Error('Resend responded 422: bad address a@b.c'), { code: 'HTTP_422' }), { method: 'POST', path: '/x' }, { kind: 'mail' })).toEqual({
      kind: 'mail',
      route: 'POST /x',
      status: null,
      organizationId: null,
      detail: 'Error HTTP_422',
    })
    expect(detailOf(Object.assign(new Error('m'), { cause: Object.assign(new Error('m2'), { name: 'NeonDbError', code: '57P01' }) }))).toBe('NeonDbError 57P01')
  })
})
