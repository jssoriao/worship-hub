/**
 * Shares songs with another church: the other church gets its own song row that uses the SAME stems
 * (songs.audio_id, files under library/<audioId>/stems/), so the stems are never copied. The small files
 * (analysis.json, chart.pro; not the analysis history) are copied, and each church edits its own after that.
 * Services, members and arrangements stay per church.
 *
 *   pnpm songs:share "<title>" ["<title>" ...] --from <slug> --to <slug> [--as "<new title>"] [--target prod]   shows the plan
 *   pnpm songs:share --all --from <slug> --to <slug> [--target prod]                                         shows the plan
 *   ... --apply                                                                                                does it
 *
 * Dry run unless --apply. A title the target church has already is skipped; an archived song, or one whose
 * stems have no audio id yet, is refused. --as renames the copy and works with one title. Dev (the default
 * target) uses the local R2 that `pnpm dev:api` serves; --target prod the real bucket. Only the KB-sized
 * small files pass through this machine, never the stems.
 */
import { spawnSync } from 'node:child_process'
import path from 'node:path'
import { openDb } from '../db/client.ts'
import { parseArgs } from './lib/cli.ts'
import { loadTarget, splitTarget } from './lib/env.ts'
import { WranglerStore } from './lib/r2.ts'
import { applyShare, describeShare, planShare } from './lib/song-share.ts'
import { churchBySlug, userIdByEmail } from './lib/songs-db.ts'
const BUCKET = 'worship-hub'
const { target, rest } = splitTarget(process.argv.slice(2))
const { positional, flags } = parseArgs(rest, ['from', 'to', 'as'])
const fail = (message: string): never => {
  console.error(message)
  process.exit(1)
}
const str = (v: string | true | undefined) => (typeof v === 'string' ? v : '')
const all = flags.all === true
if (!str(flags.from) || !str(flags.to) || (!all && positional.length === 0) || (all && positional.length > 0)) {
  fail('Usage: pnpm songs:share "<title>" ["<title>" ...] | --all  --from <slug> --to <slug> [--as "<new title>"] [--apply] [--target prod]')
}
const R2_STATE = path.join(
  spawnSync('git', ['rev-parse', '--path-format=absolute', '--git-common-dir'], { encoding: 'utf8' }).stdout.trim() || path.resolve('.git'),
  '..',
  '.wrangler',
  'state',
)
const { db, close } = openDb(loadTarget(target))
const store = new WranglerStore(BUCKET, target === 'prod' ? {} : { local: { persistTo: R2_STATE } })
try {
  const from = (await churchBySlug(db, str(flags.from))) ?? fail(`No church "${str(flags.from)}" in the ${target} database.`)
  const to = (await churchBySlug(db, str(flags.to))) ?? fail(`No church "${str(flags.to)}" in the ${target} database.`)
  const plan = await planShare(db, store, from, to, all ? 'all' : positional, flags.as === undefined ? undefined : str(flags.as))
  for (const line of describeShare(plan)) console.log(line)
  const refused = plan.items.filter((i) => i.action === 'refuse')
  if (flags.apply !== true) {
    console.log(`\nNothing was changed (${target}). Add --apply to do it.`)
  } else if (!all && refused.length > 0) {
    fail('\nNothing was changed: fix the refused title(s) above first.')
  } else {
    const operator = await userIdByEmail(db, process.env.WORSHIP_HUB_OPERATOR ?? spawnSync('git', ['config', 'user.email'], { encoding: 'utf8' }).stdout.trim())
    const done = await applyShare(db, store, plan, operator, (line) => console.log(line))
    console.log(`\nShared ${done.length} song(s) with ${to.name} (${target}).`)
  }
} catch (error) {
  fail(error instanceof Error ? error.message : String(error))
} finally {
  store.close()
  await close()
}
