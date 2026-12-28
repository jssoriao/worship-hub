import { PGlite } from '@electric-sql/pglite'
import { drizzle } from 'drizzle-orm/pglite'
import { readFile } from 'node:fs/promises'
import { inject } from 'vitest'
import { schema, type Db } from '../src/db/client.ts'

export { MIGRATIONS } from './migrations-folder.ts'

/**
 * The migrated database's files, made once for the whole run (test/global-setup.ts): starting Postgres and migrating it
 * takes about half a second, starting it from this copy a tenth of that.
 */
let migrated: Promise<Blob> | undefined
function migratedCopy(): Promise<Blob> {
  migrated ??= readFile(inject('migratedDb')).then((bytes) => new Blob([bytes]))
  return migrated
}

/** A fresh in-memory Postgres with the app's migrations applied, as Drizzle and as raw PGlite (each call its own). */
export async function freshDb(): Promise<{ pg: PGlite; db: Db }> {
  const pg = new PGlite({ loadDataDir: await migratedCopy() })
  const db = drizzle({ client: pg, schema })
  return { pg, db: db as unknown as Db }
}

/** The test sign-in the test app reads (see testApp): `user` signed in with `church` active. */
/** The first church most tests use. */
export const CHURCH_A = 'org_aaaaaaaaaaaaaaaaaaaaaaaa'
export const as = (user: string, church = CHURCH_A) => `user=${user}; church=${church}`

export async function seedChurch(pg: PGlite, id: string, slug = id) {
  await pg.query('insert into organizations (id, name, slug) values ($1, $2, $3)', [id, slug.toUpperCase(), slug])
}

export async function seedUser(pg: PGlite, id: string, email = `${id}@example.com`) {
  await pg.query('insert into users (id, name, email) values ($1, $2, $3)', [id, id, email])
}

export async function seedMember(pg: PGlite, orgId: string, userId: string, role: string) {
  await pg.query('insert into members (id, organization_id, user_id, role) values ($1, $2, $3, $4)', [`${orgId}-${userId}`, orgId, userId, role])
}

/** A session row (Better Auth's columns), optionally with an active church. */
export async function seedSession(pg: PGlite, id: string, userId: string, activeOrgId: string | null = null) {
  await pg.query(`insert into sessions (id, token, user_id, active_organization_id, expires_at) values ($1, $2, $3, $4, now() + interval '1 day')`, [id, `token-${id}`, userId, activeOrgId])
}
