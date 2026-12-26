/**
 * /api/platform/*: for the platform admin only (users.platform_admin; `platformAdmin` in tenant.ts is the one check,
 * app.ts puts it in front of this whole area). Church admins and owners are something else and get a 404 here.
 * Nothing in this area opens a church's songs or content: it reports on the service itself.
 *
 *   GET /api/platform/errors          { now, since, groups }  unexpected errors of the last 30 days, one row per kind, route and church (errors.ts)
 *   GET /api/platform/errors/latest   { now, latest }         when the newest one happened (for the dot on the sidebar link)
 *   GET /api/platform/storage         the storage report (storage.ts); ?recount=<ms> counts again what is older than that.
 *                                     `pending` > 0 means more is still to be counted: ask again.
 */
import { Hono } from 'hono'
import * as z from 'zod'
import { ERROR_KEEP_DAYS } from './errors.ts'
import { deleteOldErrors, errorGroups, inventory, latestError } from './platform-data.ts'
import { storageReport } from './storage.ts'
import type { AppEnv } from './tenant.ts'
import { only, query } from './validate.ts'
const since = () => new Date(Date.now() - ERROR_KEEP_DAYS * 86_400_000)
export const platform = new Hono<AppEnv>({ strict: false })
  .use(only('GET'))
  .get('/errors', async (c) => {
    const { db } = c.get('deps')
    const from = since()
    // rows past their 30 days are cleaned up whenever the list is read
    await deleteOldErrors(db, from)
    return c.json({ now: new Date().toISOString(), since: from.toISOString(), groups: await errorGroups(db, from) })
  })
  .get('/errors/latest', async (c) => c.json({ now: new Date().toISOString(), latest: await latestError(c.get('deps').db, since()) }))
  .get('/storage', query(z.object({ recount: z.coerce.number().int().min(0).optional() })), async (c) => {
    const { churches, songs } = await inventory(c.get('deps').db)
    return c.json(await storageReport({ bucket: c.env.FILES, churches, songs, recountBefore: c.req.valid('query').recount }))
  })
