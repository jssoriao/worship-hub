/**
 * /api/join/<token>: joining a church through a link an admin made (links.ts). Open to people who are
 * not signed in; the secret in the link is what names the church and the role.
 *
 *   GET  /api/join/<token>          the church and role, or why the link does not work
 *   POST /api/join/<token>/start    {email}  about to ask for a sign-in code at this address
 *   POST /api/join/<token>/finish            signed in: join the church with the link's role
 *
 * Between start and finish the browser runs the usual sign-in (Better Auth: Turnstile, rate limits,
 * emailed code). `start` is what lets an address without an account get a code and an account, for a
 * few minutes (auth-options.ts, auth.ts). Nobody is added to a church before their code is checked.
 */
import { Hono, type Context } from 'hono'
import * as z from 'zod'
import * as data from './data.ts'
import { doc, joinInfo, json, okBody, problem, tooMany } from './contract.ts'
import { allow, limit } from './limits.ts'
import { fail, sameOrigin, type AppEnv } from './tenant.ts'
import { body, only } from './validate.ts'

const EMAIL_MESSAGE = 'Enter a valid email address'
const start = z.object({
  email: z
    .string({ error: EMAIL_MESSAGE })
    .transform((v) => v.trim().toLowerCase())
    .pipe(z.string().max(254, EMAIL_MESSAGE).regex(/^[^\s@]+@[^\s@]+\.[^\s@]+$/, EMAIL_MESSAGE)),
})

/** What a person sees for a link that does not work (shown as the page's heading). */
const PROBLEMS: Record<data.LinkProblem, string> = {
  missing: "This join link doesn't work",
  off: 'This join link was turned off',
  used: 'This join link was already used',
  expired: 'This join link has expired',
}
// 404 for a link that never existed; 410 for one that did and no longer works
const refuse = (c: Context, p: data.LinkProblem) => (p === 'missing' ? fail(c, 404, PROBLEMS[p]) : fail(c, 410, PROBLEMS[p]))
const linkErrors = { 404: problem(PROBLEMS.missing), 410: problem('The link was turned off, used up or has expired') }
export const join = new Hono<AppEnv>({ strict: false })
  .use(sameOrigin)
  .use('/:token', only('GET'))
  .get(
    '/:token',
    doc('join', 'The church and role a join link gives, or why it does not work', { 200: json(joinInfo), ...linkErrors, 429: tooMany }),
    limit('join:get', 60, 30),
    async (c) => {
      const link = await data.findJoinLink(c.get('deps').db, c.req.param('token'))
      if (typeof link === 'string') return refuse(c, link)
      return c.json({ church: link.church, role: link.role, singleUse: link.singleUse })
    },
  )
  .use('/:token/start', only('POST'))
  .post(
    '/:token/start',
    doc('join', 'About to ask for a sign-in code at this address: lets an address with no account get one for a few minutes', { 200: json(okBody), ...linkErrors, 429: tooMany }),
    limit('join:start', 3600, 10),
    body(start),
    async (c) => {
      const { db } = c.get('deps')
      // a shared link must not become a way to send sign-in emails to anybody: this link only, 20 addresses an hour
      if (!(await allow(db, `join:start:token:${await data.hashToken(c.req.param('token'))}`, 3600, 20))) return fail(c, 429, 'Too many tries. Wait a few minutes and try again.')
      const link = await data.findJoinLink(db, c.req.param('token'))
      if (typeof link === 'string') return refuse(c, link)
      await data.addJoinRequest(db, link.id, c.req.valid('json').email)
      return c.json({ ok: true as const })
    },
  )
  .use('/:token/finish', only('POST'))
  .post(
    '/:token/finish',
    doc('join', "Signed in: join the church with the link's role. Joining again changes nothing", {
      200: json(z.object({ orgId: z.string(), already: z.boolean() })),
      401: problem('Sign in first'),
      ...linkErrors,
    }),
    async (c) => {
      const { auth, db } = c.get('deps')
      const session = await auth.api.getSession({ headers: c.req.raw.headers, returnHeaders: true })
      const user = session.response?.user
      if (!user?.email) return fail(c, 401, 'Sign in first')
      const joined = await data.joinWithLink(db, c.req.param('token'), { id: user.id, email: user.email })
      if (typeof joined === 'string') {
        // the link stopped working after the code made their account: do not leave an account in no church
        await data.removePersonIfChurchless(db, user.id, '')
        return refuse(c, joined)
      }
      return c.json(joined)
    },
  )
