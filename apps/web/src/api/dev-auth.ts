/**
 * Local development only: a Better Auth plugin that signs in as someone with a given role, with no emailed code.
 *
 *   POST /api/auth/dev/sign-in   { churchId, role }: a session for the first person with that role in that church (a "Dev <Role>"
 *                                person at <role>.dev@example.test is added there when nobody has it), in that church
 *
 * Better Auth makes the session and sets its cookie (and the bearer plugin the `set-auth-token` header for native apps), the
 * same as after an emailed code. The plugin is only loaded when `devLoginEnabled` (dev-login.ts) holds: DEV_LOGIN is "on" and
 * the app's address is plain http on this machine. Production has neither, so there the endpoint does not exist (404).
 */
import { and, asc, eq } from 'drizzle-orm'
import { createAuthEndpoint, APIError } from 'better-auth/api'
import { setSessionCookie } from 'better-auth/cookies'
import type { BetterAuthPlugin } from 'better-auth'
import * as z from 'zod'
import type { Db } from '../db/client.ts'
import { members, organizations, users } from '../db/schema/index.ts'
import { newId } from '../shared/ids.ts'
import { isRole, type Role } from '../shared/permissions.ts'

/** The first person with `role` in the church, or a made-up one added for it (the same one in every church). */
async function personFor(db: Db, churchId: string, role: Role): Promise<string> {
  const [found] = await db
    .select({ userId: members.userId })
    .from(members)
    .where(and(eq(members.organizationId, churchId), eq(members.role, role)))
    .orderBy(asc(members.createdAt))
    .limit(1)
  if (found) return found.userId
  // straight into the tables: Better Auth's own user creation refuses addresses without a join link (auth-options.ts)
  const email = `${role}.dev@example.test`
  const [existing] = await db.select({ id: users.id }).from(users).where(eq(users.email, email))
  const userId = existing?.id ?? newId('user')
  if (!existing) await db.insert(users).values({ id: userId, name: `Dev ${role[0].toUpperCase()}${role.slice(1)}`, email, emailVerified: true })
  await db
    .insert(members)
    .values({ id: newId('member'), organizationId: churchId, userId, role })
    .onConflictDoUpdate({ target: [members.organizationId, members.userId], set: { role } })
  return userId
}

export const devSignIn = (db: Db) =>
  ({
    id: 'dev-sign-in',
    endpoints: {
      devSignIn: createAuthEndpoint(
        '/dev/sign-in',
        { method: 'POST', body: z.object({ churchId: z.string().min(1).max(64), role: z.string().refine(isRole, 'Unknown role') }) },
        async (ctx) => {
          const { churchId, role } = ctx.body
          const [church] = await db.select({ id: organizations.id }).from(organizations).where(eq(organizations.id, churchId))
          if (!church) throw new APIError('NOT_FOUND', { message: 'No such church' })
          const userId = await personFor(db, churchId, role as Role)
          const user = await ctx.context.internalAdapter.findUserById(userId)
          if (!user) throw new APIError('NOT_FOUND', { message: 'No such person' })
          // in the church asked for (the session create hook only picks one when none is given)
          const session = await ctx.context.internalAdapter.createSession(userId, false, { activeOrganizationId: churchId })
          await setSessionCookie(ctx, { session, user })
          return ctx.json({ ok: true as const })
        },
      ),
    },
  }) satisfies BetterAuthPlugin
