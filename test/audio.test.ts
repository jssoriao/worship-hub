import { beforeEach, describe, expect, it } from 'vitest'
import type { Db } from '../src/db/client.ts'
import { isId } from '../src/shared/ids.ts'
import { assertSharedOk, audioRoot, resolvePublishAudio } from '../src/cli/lib/audio.ts'
import { ensureSong } from '../src/cli/lib/songs-db.ts'
import { freshDb, seedChurch } from './helpers.ts'
const A = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
const B = 'org_bbbbbbbbbbbbbbbbbbbbbbbb'
const AUD = 'aud_cccccccccccccccccccccccc'
let pg: Awaited<ReturnType<typeof freshDb>>['pg']
let db: Db
beforeEach(async () => {
  ;({ pg, db } = await freshDb())
  await seedChurch(pg, A, 'a')
  await seedChurch(pg, B, 'b')
})
describe('publish audio', () => {
  it('mints an audio id for a song with no row yet', async () => {
    const r = await resolvePublishAudio(db, A, 'New')
    expect(r).toMatchObject({ isNew: true, sharedWith: 0 })
    expect(isId('audio', r.audioId)).toBe(true)
    const made = await ensureSong(db, A, 'New', { stems: true }, null, r.audioId)
    expect(made.created).toBe(true)
    expect((await pg.query<{ audio_id: string }>('select audio_id from songs where id = $1', [made.id])).rows[0].audio_id).toBe(r.audioId)
  })
  it('reuses the audio of an existing row and counts the songs that share it', async () => {
    await pg.query(`insert into songs (id, organization_id, title, audio_id) values ('s1', $1, 'T', $3), ('s2', $2, 'Other', $3)`, [A, B, AUD])
    expect(await resolvePublishAudio(db, A, 'T')).toEqual({ audioId: AUD, sharedWith: 1, isNew: false })
  })
  it('stops a publish into shared audio unless --shared-ok, and says how many songs share it', async () => {
    await pg.query(`insert into songs (id, organization_id, title, audio_id) values ('s1', $1, 'T', $3), ('s2', $2, 'Other', $3), ('s3', $2, 'Third', $3)`, [A, B, AUD])
    const audio = await resolvePublishAudio(db, A, 'T')
    expect(() => assertSharedOk(audio, 'T', false)).toThrow(/shares its stems with 2 other song\(s\).*--shared-ok/)
    expect(() => assertSharedOk(audio, 'T', true)).not.toThrow()
    expect(() => assertSharedOk({ audioId: AUD, sharedWith: 0, isNew: false }, 'T', false)).not.toThrow()
  })
  it('leaves an existing row without audio in its own folder', async () => {
    await pg.query(`insert into songs (id, organization_id, title) values ('s1', $1, 'T')`, [A])
    expect(await resolvePublishAudio(db, A, 'T')).toEqual({ audioId: null, sharedWith: 0, isNew: false })
  })
  it('never overwrites the audio of an existing row, and never matches by title across churches', async () => {
    await pg.query(`insert into songs (id, organization_id, title, audio_id) values ('s1', $1, 'T', $2)`, [A, AUD])
    await ensureSong(db, A, 'T', { stems: true }, null, 'aud_dddddddddddddddddddddddd')
    expect((await pg.query<{ audio_id: string }>(`select audio_id from songs where id = 's1'`)).rows[0].audio_id).toBe(AUD)
    expect((await resolvePublishAudio(db, B, 'T')).isNew).toBe(true)
  })
  it('builds the audio root only for a real audio id', () => {
    expect(audioRoot(AUD)).toBe(`library/${AUD}`)
    expect(() => audioRoot('../x')).toThrow()
  })
})
