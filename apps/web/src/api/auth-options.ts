/**
 * Better Auth configuration. The tables are Drizzle tables in src/db/schema/auth.ts, created by the
 * app's migrations; test/auth-schema.test.ts checks they match what this configuration needs.
 *
 * Invite-only, emailed 6-digit code only: there is no password sign-in and no open sign-up.
 * A church is a Better Auth organization; people are in it through `member` rows. Churches are added
 * with `pnpm churches add`; people with `pnpm members add`, in Members, or by opening a join link
 * (src/api/join.ts). A sign-in may create an account only for an address that came through a working
 * join link in the last few minutes (the user create hook below); every other new address is refused.
 */
import { drizzleAdapter } from 'better-auth/adapters/drizzle'
import { APIError, createAuthMiddleware } from 'better-auth/api'
import { bearer, captcha, emailOTP, organization } from 'better-auth/plugins'
import type { Db } from '../db/client.ts'
import * as schema from '../db/schema/index.ts'
import { ac, roles } from '../shared/permissions.ts'
import { hasJoinRequest, recordSignIn } from './data.ts'
import { devSignIn } from './dev-auth.ts'
import { ID_PREFIX, newId, type IdKind } from '../shared/ids.ts'

/** The id kind of a Better Auth model; a model without one (a new plugin table) needs a prefix in ID_PREFIX first. */
function idKindOf(model: string): IdKind {
  if (Object.hasOwn(ID_PREFIX, model)) return model as IdKind
  throw new Error(`No id prefix for the Better Auth model "${model}": add one to ID_PREFIX in src/shared/ids.ts`)
}

export const CODE_MINUTES = 10

export type AuthDeps = {
  /** Public origin of the app. Also the only trusted origin. */
  baseURL: string
  secret: string
  /** The database. In the Worker it stands for the current request's connection (see auth.ts). */
  db: Db
  /**
   * Called for every sign-in request, member or not. The caller decides whether to send mail,
   * so the HTTP response never reveals whether an address is registered.
   */
  sendCode: (email: string, code: string) => void
  /** Keeps work running after the response is sent (ctx.waitUntil in the Worker). */
  background: (task: Promise<unknown>) => void
  /** Local development only: sign in as a role without a code (dev-auth.ts). Only when devLoginEnabled (dev-login.ts) holds. */
  devSignIn?: boolean
  /**
   * Cloudflare Turnstile secret: asking for a sign-in code then needs a token from the widget on the
   * sign-in page (header x-captcha-response), so scripts cannot make the site send mail. An empty
   * secret refuses every request for a code (fails closed). Leave it out only where no HTTP request
   * arrives (the CLI, schema tests).
   */
  turnstileSecret?: string
  /**
   * May this address be sent a code now (limits.ts: one a minute, five an hour)? Asked after the captcha has passed and
   * before a code is made: a new code replaces the one already emailed, so a request that will not be emailed must not
   * make one. Leave it out where there are no limits (the CLI, tests about other things).
   */
  mayRequestCode?: (email: string) => Promise<boolean>
}

/** The endpoint that sends a sign-in code: the one worth protecting from scripts. */
export const CAPTCHA_ENDPOINTS = ['/email-otp/send-verification-otp']
/** The widget's action on the sign-in page (checked by the server, so a token from elsewhere is refused). */
export const CAPTCHA_ACTION = 'sign-in'
/** Cloudflare's test secrets (they report no action and hostname example.com), used in development and tests. */
const isTestSecret = (secret: string) => /^[123]x0{31}AA$/.test(secret)

type Adapter = {
  findMany<T>(args: { model: string; where?: { field: string; value: unknown }[]; sortBy?: { field: string; direction: 'asc' | 'desc' }; limit?: number }): Promise<T[]>
}

/** Better Auth paths (below /api/auth) that only read the caller's own session and churches. */
export const UNLIMITED_READS = ['/ok', '/get-session', '/organization/list', '/organization/get-active-member', '/organization/get-active-member-role', '/organization/has-permission']
export function authOptions(deps: AuthDeps) {
  return {
    baseURL: deps.baseURL,
    hooks: {
      // After the captcha (a plugin's onRequest, which runs first) and before the endpoint stores a code: a limited
      // request is answered like any other and changes nothing, so the code the person already has keeps working, and a
      // request without a solved widget never reaches this point or the counters.
      before: createAuthMiddleware(async (ctx) => {
        if (ctx.path !== '/email-otp/send-verification-otp' || !deps.mayRequestCode) return
        const email = (ctx.body as { email?: unknown } | undefined)?.email
        if (typeof email === 'string' && !(await deps.mayRequestCode(email))) return ctx.json({ success: true })
      }),
    },
    secret: deps.secret,
    // tables are looked up by their plural export names (users, sessions, ...) and columns by TypeScript name
    database: drizzleAdapter(deps.db, { provider: 'pg', schema, usePlural: true }),
    trustedOrigins: [deps.baseURL],

    user: {
      additionalFields: {
        // The platform super admin (outside any church): runs Music.AI, manages any church from the CLI.
        // input:false = a client can never set it; only src/cli/members.ts does.
        platformAdmin: { type: 'boolean' as const, required: false, defaultValue: false, input: false },
      },
    },
    databaseHooks: {
      user: {
        create: {
          // the only way to a new account: a join link opened lately with this address
          before: async (user: { email: string }) => {
            // answered as a wrong code, so a refused sign-up looks like any failed sign-in
            if (!(await hasJoinRequest(deps.db, user.email))) throw new APIError('BAD_REQUEST', { message: 'Invalid OTP' })
          },
        },
      },
      session: {
        create: {
          // Sign in lands in the person's (earliest) church. Several churches: the app offers a switcher.
          before: async (session: { userId: string }, ctx: unknown) => {
            const adapter = (ctx as { context?: { adapter?: Adapter } } | null)?.context?.adapter
            if (!adapter) return
            const first = await adapter.findMany<{ organizationId: string }>({
              model: 'member',
              where: [{ field: 'userId', value: session.userId }],
              sortBy: { field: 'createdAt', direction: 'asc' },
              limit: 1,
            })
            // a session made for a given church keeps it (dev-auth.ts); a sign-in gets the earliest one
            const given = (session as { activeOrganizationId?: string | null }).activeOrganizationId
            return { data: { ...session, activeOrganizationId: given ?? first[0]?.organizationId ?? null } }
          },
          // the last sign-in, for the Members page
          after: async (session: { userId: string; createdAt?: Date }) => {
            await recordSignIn(deps.db, session.userId, session.createdAt ?? new Date())
          },
        },
      },
    },

    session: {
      expiresIn: 60 * 60 * 24 * 30, // stay signed in for 30 days
      updateAge: 60 * 60 * 24, // and extend the session when used, at most once a day
      // A signed cookie lets /api/songs/* range requests skip the database. Removing a member
      // therefore takes up to maxAge to apply to sessions that are already open.
      cookieCache: { enabled: true, maxAge: 5 * 60 },
    },

    rateLimit: {
      enabled: true,
      storage: 'database' as const, // in-memory counters are useless across Workers isolates
      window: 60,
      max: 60,
      // Reads of a signed-in session skip the limiter: each check costs two database round trips. Sign-in
      // (asking for and redeeming a code), sign-out and switching church stay limited.
      customRules: {
        ...Object.fromEntries(UNLIMITED_READS.map((path) => [path, false as const])),
        // loose: a whole church can share one address. Per person limits are in limits.ts
        '/email-otp/send-verification-otp': { window: 600, max: 30 },
        '/sign-in/email-otp': { window: 600, max: 60 },
      },
    },

    advanced: {
      cookiePrefix: 'worship-hub',
      useSecureCookies: deps.baseURL.startsWith('https://'),
      ipAddress: { ipAddressHeaders: ['cf-connecting-ip'] },
      database: {
        // A fresh auth instance per isolate would otherwise re-inspect the schema on every request
        validateSchema: false,
        // every id is `<prefix>_<24 chars>` (src/shared/ids.ts), the same as the app's own tables
        generateId: ({ model }: { model: string }) => newId(idKindOf(model)),
      },
      backgroundTasks: { handler: deps.background },
    },

    plugins: [
      ...(deps.turnstileSecret === undefined
        ? []
        : [
            captcha({
              provider: 'cloudflare-turnstile' as const,
              secretKey: deps.turnstileSecret,
              endpoints: CAPTCHA_ENDPOINTS,
              // a real widget must have been solved on this site's own address, for this action; Cloudflare's
              // test keys report neither, so development checks only that a token was sent and accepted
              ...(isTestSecret(deps.turnstileSecret) ? {} : { expectedAction: CAPTCHA_ACTION, allowedHostnames: [new URL(deps.baseURL).hostname] }),
            }),
          ]),
      // Native apps keep the session token themselves: sign-in answers with it in the `set-auth-token` header, and
      // `Authorization: Bearer <token>` then stands for the session, the same one the cookie names (the web app keeps its cookie).
      // The signature is required, so the bare token stored in the database is not a credential.
      bearer({ requireSignature: true }),
      ...(deps.devSignIn ? [devSignIn(deps.db)] : []),
      organization({
        ac,
        roles,
        creatorRole: 'owner' as const,
        // churches are made by the CLI, never by a user
        allowUserToCreateOrganization: false,
      }),
      emailOTP({
        otpLength: 6,
        expiresIn: CODE_MINUTES * 60,
        // Wrong guesses allowed per code; after that the code is dead and a new one is needed
        allowedAttempts: 3,
        // A redeemed code may create an account, but only the user create hook above lets one be made
        // (join links). The sender decides who gets an email at all (auth.ts: people with an account
        // or a join request), so strangers never get one.
        disableSignUp: false,
        storeOTP: 'hashed',
        sendVerificationOTP: async ({ email, otp, type }) => {
          // Only sign-in codes exist in this app; password reset and email change are not enabled
          if (type === 'sign-in') deps.sendCode(email, otp)
        },
      }),
    ],
  }
}
