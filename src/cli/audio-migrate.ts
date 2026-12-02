/**
 * Moves songs' stems into the shared layout (library/<audio>/stems/) and sets songs.audio_id. The files are
 * copied by the mover Worker inside Cloudflare (src/mover); nothing big passes through this machine.
 *
 *   pnpm audio:migrate --mover <url> --dry-run [--church <slug>] [--song "<title>"] [--target prod]   counts only
 *   pnpm audio:migrate --mover <url> [--church <slug>] [--song "<title>"] [--target prod]             copy, check, set audio_id
 *   pnpm audio:migrate --mover <url> --finish [...]                                                     delete the legacy stems
 *
 * The bearer token is the environment variable MOVER_TOKEN. Default target dev (development database, and
 * the local R2 when the mover runs with `wrangler dev`); production needs an explicit --target prod.
 * Steps for production: docs/infra.md.
 */
import { openDb } from '../db/client.ts'
import { parseArgs } from './lib/cli.ts'
import { describeResults, finishSongs, migrateSongs, type Mover, type MoverFile } from './lib/audio-migrate.ts'
import { loadTarget, splitTarget } from './lib/env.ts'
import { churchBySlug } from './lib/songs-db.ts'
const { target, rest } = splitTarget(process.argv.slice(2))
const { flags } = parseArgs(rest, ['mover', 'church', 'song'])
const fail = (message: string): never => {
  console.error(message)
  process.exit(1)
}
const str = (v: string | true | undefined) => (typeof v === 'string' ? v : '')
const url = str(flags.mover).replace(/\/+$/, '')
const token = process.env.MOVER_TOKEN
if (!url || !token) fail('Usage: MOVER_TOKEN=<token> pnpm audio:migrate --mover <url> [--dry-run | --finish] [--church <slug>] [--song "<title>"] [--target prod]')
const post = async <T>(route: string, body: unknown): Promise<T> => {
  const res = await fetch(`${url}${route}`, { method: 'POST', headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, body: JSON.stringify(body) })
  if (!res.ok) throw new Error(`mover ${route}: ${res.status} ${await res.text()}`)
  return (await res.json()) as T
}
const mover: Mover = {
  list: (prefix) => post<MoverFile[]>('/list', { prefix }),
  copy: (from, to, limit) => post('/copy', { from, to, limit }),
  delete: (prefix, limit) => post('/delete', { prefix, limit }),
}
const { db, close } = openDb(loadTarget(target))
try {
  const church = flags.church ? ((await churchBySlug(db, str(flags.church))) ?? fail(`No church "${str(flags.church)}" in the ${target} database.`)) : null
  const opts = { orgId: church?.id, title: flags.song ? str(flags.song) : undefined, dryRun: flags['dry-run'] === true, log: (line: string) => console.log(line) }
  console.log(`${flags.finish === true ? 'Finish' : 'Migrate'} (${target}${opts.dryRun ? ', dry run' : ''}) through ${url}`)
  const results = flags.finish === true ? await finishSongs(db, mover, opts) : await migrateSongs(db, mover, opts)
  console.log(describeResults(results, opts.dryRun ? 'Would handle' : 'Done'))
  if (results.some((r) => r.status === 'failed')) process.exitCode = 1
} catch (error) {
  fail(error instanceof Error ? error.message : String(error))
} finally {
  await close()
}
