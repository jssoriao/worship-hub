/**
 * Where a song's stems live. A song row with an audio id (`songs.audio_id`) keeps them at
 * library/<audioId>/stems/, shared by every song row with that id; a row without one still has them in
 * its own folder (churches/<churchId>/songs/<songId>/stems/). Audio ids are minted here or by a
 * migration, never derived from a title: the same title can be a different recording.
 */
import { and, eq } from 'drizzle-orm'
import { audioUsers } from '../../api/data.ts'
import type { Db } from '../../db/client.ts'
import { songs } from '../../db/schema/index.ts'
import { isId, newId } from '../../shared/ids.ts'
/** The bucket prefix (no trailing slash) of an audio's files. */
export const audioRoot = (audioId: string): string => {
  if (!isId('audio', audioId)) throw new Error(`"${audioId}" is not an audio id.`)
  return `library/${audioId}`
}
export const newAudioId = (): string => newId('audio')
export interface PublishAudio {
  /** null: the song's stems stay in its own folder (an existing row that is not migrated yet) */
  audioId: string | null
  /** how many other song rows (archived too) use this audio */
  sharedWith: number
  /** no row yet: the audio id is new, and goes on the row that is created */
  isNew: boolean
}
/** The audio a publish of `title` into this church writes to. */
export async function resolvePublishAudio(db: Db, orgId: string, title: string): Promise<PublishAudio> {
  const [row] = await db
    .select({ id: songs.id, audioId: songs.audioId })
    .from(songs)
    .where(and(eq(songs.organizationId, orgId), eq(songs.title, title)))
  if (!row) return { audioId: newAudioId(), sharedWith: 0, isNew: true }
  if (!row.audioId) return { audioId: null, sharedWith: 0, isNew: false }
  return { audioId: row.audioId, sharedWith: await audioUsers(db, row.audioId, row.id), isNew: false }
}

/** A publish into audio that other songs use changes it for all of them: stop unless --shared-ok was given. */
export function assertSharedOk(audio: PublishAudio, title: string, sharedOk: boolean): void {
  if (audio.sharedWith > 0 && !sharedOk)
    throw new Error(`"${title}" shares its stems with ${audio.sharedWith} other song(s) (other churches too): publishing changes them for all of them. Rerun with --shared-ok to go ahead.`)
}
