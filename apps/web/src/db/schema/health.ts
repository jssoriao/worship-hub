/**
 * Unexpected errors the Worker met, one short row each, for the platform admin's Health page. Kept 30 days.
 * A row never holds a person (no email, name or user id), a message, a request body or a secret: only what
 * kind of failure, where (the route with ids replaced) and which church was affected.
 */
import { index, integer, pgTable, text, timestamp } from 'drizzle-orm/pg-core'
import { pk } from './ids.ts'
export const errorEvents = pgTable(
  'error_events',
  {
    id: pk('errorEvent'),
    createdAt: timestamp('created_at', { withTimezone: true, mode: 'date' }).notNull().defaultNow(),
    /** mail, database, storage or other (src/api/errors.ts) */
    kind: text('kind').notNull(),
    /** "GET /api/songs/:id/stems/manifest.json": the path with ids and tokens replaced */
    route: text('route').notNull(),
    status: integer('status'),
    /** the church the request was for, when known; no foreign key so a row outlives a deleted church */
    organizationId: text('organization_id'),
    /** the error's class and code, for example "NeonDbError 08006"; never its message */
    detail: text('detail').notNull().default(''),
  },
  (t) => [index('error_events_created_at_idx').on(t.createdAt)],
)
