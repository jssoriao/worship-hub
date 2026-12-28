// Runs once before any test file: applies the app's migrations to one in-memory Postgres and saves its files, so every
// test starts from a copy of it (test/helpers.ts freshDb) instead of starting Postgres and migrating again.
import { mkdtemp, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { PGlite } from '@electric-sql/pglite'
import { drizzle } from 'drizzle-orm/pglite'
import { migrate } from 'drizzle-orm/pglite/migrator'
import type { TestProject } from 'vitest/node'
import { MIGRATIONS } from './migrations-folder.ts'

declare module 'vitest' {
  export interface ProvidedContext {
    /** where the migrated database's files are (a tarball PGlite can start from) */
    migratedDb: string
  }
}

export default async function setup(project: TestProject) {
  const dir = await mkdtemp(join(tmpdir(), 'worship-hub-test-db-'))
  const file = join(dir, 'migrated.tar')
  const pg = new PGlite()
  await migrate(drizzle({ client: pg }), { migrationsFolder: MIGRATIONS })
  await writeFile(file, Buffer.from(await (await pg.dumpDataDir('none')).arrayBuffer()))
  await pg.close()
  project.provide('migratedDb', file)
  return () => rm(dir, { recursive: true, force: true })
}
