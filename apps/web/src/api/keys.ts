/**
 * R2 object keys. The files of a song live under one prefix:
 *
 *   churches/<churchId>/songs/<songId>/<rest>
 *
 * <rest> is stems/manifest.json, stems/<file>, stems/<tier>/<file>, chart.pro, analysis.json,
 * analysis/history/<time>.json. A song with an audio id (songs.audio_id) keeps its stems apart, shared by
 * every song row with that id: library/<audioId>/stems/<...>. A song without one keeps them in its own folder. The public URL is /api/songs/<songId>/<rest>: the church comes from the
 * session, never from the URL. A key can only be built for ids of the right shape, and <rest> can
 * never climb out of the song's prefix.
 */
import { isId } from '../shared/ids.ts'

export function songPrefix(orgId: string, songId: string): string | null {
  if (!isId('organization', orgId) || !isId('song', songId)) return null
  return `churches/${orgId}/songs/${songId}/`
}

const unsafe = (v: string) => v === '' || v === '.' || v === '..' || v.includes('/') || v.includes('\\') || v.includes('\0')

export function songKey(orgId: string, songId: string, rest: string[]): string | null {
  const prefix = songPrefix(orgId, songId)
  if (!prefix || rest.length === 0 || rest.some(unsafe)) return null
  return prefix + rest.join('/')
}

/** library/<audioId>/<rest>: the stems that songs of several churches share. Null for a malformed id or an unsafe segment. */
export function audioKey(audioId: string, rest: string[]): string | null {
  if (!isId('audio', audioId) || rest.length === 0 || rest.some(unsafe)) return null
  return `library/${audioId}/${rest.join('/')}`
}
/** The key to read a file of a song: stems of a song with an audio id come from library/, everything else from the song's folder. */
export function songFileKey(orgId: string, songId: string, audioId: string | null, rest: string[]): string | null {
  if (rest[0] === 'stems' && audioId !== null) return audioKey(audioId, rest)
  return songKey(orgId, songId, rest)
}
export type SongPath =
  | { kind: 'index' }
  | { kind: 'new' }
  | { kind: 'song'; songId: string; rest: string[]; trailingSlash: boolean }

/** "/api/songs/index.json", "/api/songs/new", "/api/songs/<id>", "/api/songs/<id>/<rest...>" (percent-decoded). Null for anything else. */
export function parseSongPath(pathname: string): SongPath | null {
  if (!pathname.startsWith('/api/songs/')) return null
  const raw = pathname.slice('/api/songs/'.length)
  if (raw === 'index.json') return { kind: 'index' }
  if (raw === 'new') return { kind: 'new' }
  const trailingSlash = raw.endsWith('/')
  const parts = raw.split('/')
  if (trailingSlash) parts.pop()
  const segments: string[] = []
  for (const part of parts) {
    let value: string
    try {
      value = decodeURIComponent(part)
    } catch {
      return null
    }
    if (unsafe(value)) return null
    segments.push(value)
  }
  const [songId, ...rest] = segments
  if (!songId || !isId('song', songId)) return null
  return { kind: 'song', songId, rest, trailingSlash }
}
