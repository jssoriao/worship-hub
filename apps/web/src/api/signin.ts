/**
 * POST /api/auth/app/request-code {email}: asks for a sign-in code the way the native apps do, which cannot run the web
 * page's Turnstile widget. It does what Better Auth's own `email-otp/send-verification-otp` does (the web app keeps using
 * that one, behind Turnstile) and answers `{ success: true }` whether or not the address belongs to anyone. What keeps it
 * from being a way to send mail: limits.ts (per address 5 an hour and one a minute, 300 emails a day, mail only to members
 * and people joining) and the per network address limit below. Because a script can use it too, Turnstile on the web
 * page slows casual abuse only.
 */
import { Hono } from 'hono'
import * as z from 'zod'
import { doc, json, tooMany } from './contract.ts'
import { emailAddress } from './email.ts'
import { limit } from './limits.ts'
import type { AppEnv } from './tenant.ts'
import { body, only } from './validate.ts'

export const appSignIn = new Hono<AppEnv>({ strict: false })
  .use('/request-code', only('POST'))
  .post(
    '/request-code',
    doc('auth', 'Ask for a 6-digit sign-in code by email. It is sent only to people with an account or a join link in progress; the answer is the same for everyone', {
      200: json(z.object({ success: z.literal(true) })),
      429: tooMany,
    }),
    // loose, like Better Auth's own limit on its endpoint: a whole church can share one network address
    limit('otp:ip', 600, 30),
    body(z.object({ email: emailAddress })),
    async (c) => {
      // the address's own limits are checked inside, before a code is made (mayRequestCode in auth-options.ts)
      await c.get('deps').requestCode(c.req.valid('json').email)
      return c.json({ success: true as const })
    },
  )
