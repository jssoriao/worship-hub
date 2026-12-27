/**
 * The API's OpenAPI document (contracts/openapi.json), built from the real app: the routes' validators and descriptions
 * (contract.ts) for everything under /api except /api/auth, which comes from Better Auth's own description, cut down to the
 * endpoints the apps use (AUTH_PATHS). Platform admin and local development routes are left out: no app calls them.
 */
import { betterAuth } from 'better-auth'
import { openAPI } from 'better-auth/plugins'
import { generateSpecs } from 'hono-openapi'
import { authOptions } from './auth-options.ts'
import { createApp } from './app.ts'
import { AUTH_PATHS } from './tenant.ts'

/**
 * The Better Auth endpoints the description takes from Better Auth: all of AUTH_PATHS but the code request, which the apps make
 * through /api/auth/app/request-code (signin.ts): Better Auth's own is behind the web page's Turnstile check.
 */
const FROM_BETTER_AUTH = AUTH_PATHS.filter((path) => path !== '/email-otp/send-verification-otp')

/** The name of each operation, which the apps' generated clients turn into function names. Every operation needs one (a test checks). */
export const OPERATION_IDS: Record<string, string> = {
  'GET /api/auth/ok': 'getAuthStatus',
  'GET /api/auth/get-session': 'getSession',
  'POST /api/auth/sign-out': 'signOut',
  'POST /api/auth/app/request-code': 'requestSignInCode',
  'POST /api/auth/sign-in/email-otp': 'signInWithCode',
  'POST /api/auth/organization/set-active': 'setActiveChurch',
  'GET /api/auth/organization/list': 'listMyChurches',
  'GET /api/auth/organization/get-active-member': 'getActiveMember',
  'GET /api/auth/organization/get-active-member-role': 'getActiveMemberRole',
  'POST /api/auth/organization/has-permission': 'hasPermission',
  'GET /api/church/members': 'listMembers',
  'POST /api/church/members': 'addMember',
  'PATCH /api/church/members/{memberId}': 'updateMember',
  'DELETE /api/church/members/{memberId}': 'removeMember',
  'GET /api/church/links': 'listJoinLinks',
  'POST /api/church/links': 'createJoinLink',
  'DELETE /api/church/links/{linkId}': 'deleteJoinLink',
  'GET /api/church/services': 'listServices',
  'POST /api/church/services': 'createService',
  'GET /api/church/services/next': 'getNextService',
  'GET /api/church/services/people': 'listServicePeople',
  'GET /api/church/services/{serviceId}': 'getService',
  'PATCH /api/church/services/{serviceId}': 'updateService',
  'DELETE /api/church/services/{serviceId}': 'deleteService',
  'POST /api/church/services/{serviceId}/clone': 'cloneService',
  'PUT /api/church/services/{serviceId}/items': 'saveServiceItems',
  'GET /api/church/ai': 'getAiUsage',
  'POST /api/church/ai/estimate': 'estimateAi',
  'GET /api/join/{token}': 'getJoinLink',
  'POST /api/join/{token}/start': 'startJoin',
  'POST /api/join/{token}/finish': 'finishJoin',
  'GET /api/songs/index.json': 'listSongs',
  'GET /api/songs/admin.json': 'listAllSongs',
  'POST /api/songs/new': 'createSong',
  'POST /api/songs/{songId}/archive': 'archiveSong',
  'POST /api/songs/{songId}/restore': 'restoreSong',
  'PATCH /api/songs/{songId}': 'updateSong',
  'GET /api/songs/{songId}/arrangements': 'listArrangements',
  'GET /api/songs/{songId}/arrangements/{arrangementId}': 'getArrangement',
  'PUT /api/songs/{songId}/arrangements/{arrangementId}': 'saveArrangement',
  'DELETE /api/songs/{songId}/arrangements/{arrangementId}': 'deleteArrangement',
  'GET /api/songs/{songId}/stems/manifest.json': 'getStemManifest',
  'GET /api/songs/{songId}/stems/{file}': 'getStem',
  'GET /api/songs/{songId}/stems/{tier}/{file}': 'getStemInQuality',
  'GET /api/songs/{songId}/chart.pro': 'getChart',
  'PUT /api/songs/{songId}/chart.pro': 'saveChart',
  'GET /api/songs/{songId}/analysis.json': 'getAnalysis',
  'PUT /api/songs/{songId}/analysis.json': 'saveAnalysis',
  'GET /api/songs/{songId}/analysis/history': 'listAnalysisVersions',
  'GET /api/songs/{songId}/analysis/history/{file}': 'getAnalysisVersion',
}
/** Operations anybody may call without signing in. */
const PUBLIC = new Set(['getAuthStatus', 'requestSignInCode', 'signInWithCode', 'getJoinLink', 'startJoin'])
const METHODS = ['get', 'put', 'post', 'delete', 'patch'] as const

type Json = Record<string, unknown>
type Operation = Json & { operationId?: string; security?: unknown; tags?: string[] }
type Paths = Record<string, Record<string, Operation>>
type Document = { openapi: string; info: Json; servers: unknown; paths: Paths; components: { schemas?: Record<string, unknown>; securitySchemes?: Json }; security?: unknown; tags?: unknown }

/** Better Auth's description of the endpoints in AUTH_PATHS, below /api/auth. */
async function authSpec(): Promise<{ paths: Paths; schemas: Record<string, unknown> }> {
  const options = authOptions({ baseURL: 'https://worshiphub.jssoriao.dev', secret: 'kT7vQ2mX9pL4wZ8nR1bC5dF3hJ6yG0sA', db: {} as never, background: () => {}, sendCode: () => {} })
  const auth = betterAuth({ ...options, plugins: [...options.plugins, openAPI()] } as never) as unknown as { api: { generateOpenAPISchema: () => Promise<Document> } }
  const all = await auth.api.generateOpenAPISchema()
  const paths: Paths = {}
  for (const path of FROM_BETTER_AUTH) {
    const item = all.paths[path]
    if (!item) throw new Error(`Better Auth has no ${path}: update AUTH_PATHS`)
    paths[`/api/auth${path}`] = item
  }
  const schemas = all.components.schemas ?? {}
  // A church's settings (theme, app name: src/shared/theme.ts) are JSON text in the database. Better Auth says "string", but
  // some of its endpoints answer them parsed (an object), others as the text: described as any value, so a client reads both.
  const organization = schemas.Organization as { properties?: Record<string, unknown> } | undefined
  if (organization?.properties?.metadata) organization.properties.metadata = { description: "The church's settings: JSON text, or the same parsed" }
  return { paths, schemas }
}

/** Every `#/components/schemas/<name>` a document part points at, followed through the schemas it reaches. */
function referenced(part: unknown, schemas: Record<string, unknown>, found = new Set<string>()): Set<string> {
  const text = JSON.stringify(part)
  for (const m of text.matchAll(/#\/components\/schemas\/([\w.-]+)/g)) {
    if (!found.has(m[1]) && m[1] in schemas) {
      found.add(m[1])
      referenced(schemas[m[1]], schemas, found)
    }
  }
  return found
}

type Schema = Record<string, unknown>
const isNull = (s: unknown) => !!s && typeof s === 'object' && (s as Schema).type === 'null' && Object.keys(s as Schema).length === 1
/** The other branch of `anyOf: [X, { type: 'null' }]` (or oneOf), if `schema` is that. */
function nullableOf(schema: unknown): Schema | undefined {
  if (!schema || typeof schema !== 'object') return undefined
  const s = schema as Schema
  const branches = (s.anyOf ?? s.oneOf) as unknown[] | undefined
  if (!Array.isArray(branches) || branches.length !== 2 || Object.keys(s).some((k) => !['anyOf', 'oneOf', 'description', 'default'].includes(k))) return undefined
  const other = branches.find((b) => !isNull(b))
  return branches.some(isNull) && other && typeof other === 'object' ? { ...(other as Schema), ...(s.description ? { description: s.description } : {}), ...('default' in s ? { default: s.default } : {}) } : undefined
}

/**
 * Small rewrites so code generators can read the document (Swift OpenAPI Generator, which uses OpenAPIKit). They keep the
 * meaning, as far as a generated client can tell:
 * - A tuple is `prefixItems` plus `items: false` ("nothing after these"). OpenAPIKit cannot read the boolean schema, so it
 *   is dropped: the places stay described.
 * - "X or null" (`anyOf: [X, { type: 'null' }]`, what Zod writes for `.nullable()` of anything but a plain type) is not
 *   understood, and the whole property is lost. A plain type becomes `type: [t, 'null']`; anything else (a reference, an
 *   enum) becomes X and leaves `required`, which a generated client reads the same way: the value may be absent.
 *   (Swift cannot tell "null" from "left out" when it sends, so clearing such a field needs a hand-written request.)
 */
function forGenerators(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(forGenerators)
  if (!value || typeof value !== 'object') return value
  const out: Schema = {}
  for (const [key, child] of Object.entries(value)) {
    if (key === 'items' && child === false && 'prefixItems' in value) continue
    out[key] = forGenerators(child)
  }
  if (out.properties && typeof out.properties === 'object') {
    const properties = out.properties as Record<string, unknown>
    let required = Array.isArray(out.required) ? (out.required as string[]) : undefined
    for (const [name, schema] of Object.entries(properties)) {
      const other = nullableOf(schema)
      if (!other) continue
      if (typeof other.type === 'string' && !('enum' in other) && !('$ref' in other)) properties[name] = { ...other, type: [other.type, 'null'] }
      else {
        properties[name] = other
        required = required?.filter((r) => r !== name)
      }
    }
    if (required) {
      if (required.length > 0) out.required = required
      else delete out.required
    }
  }
  return out
}

export async function buildSpec(): Promise<object> {
  // the routes are only read, never called, so no request context is needed
  const app = createApp(async () => {})
  const ours = (await generateSpecs(app, {
    // the songs' index.json and the like are API routes, not static files
    excludeStaticFile: false,
    exclude: [/^\/api\/(platform|dev)(\/|$)/],
    // a failed request check answers { error } like every other error (validate.ts)
    defaultValidationErrorResponse: {
      description: 'The request is not valid',
      content: { 'application/json': { schema: { type: 'object', properties: { error: { type: 'string' } }, required: ['error'] } } },
    },
    documentation: {
      openapi: '3.1.0',
      info: {
        title: 'Worship Hub API',
        version: '1.0.0',
        description:
          'One church per request: the church is the active church of the session, never part of the path. Sign in with an emailed code (POST /api/auth/email-otp/send-verification-otp, then POST /api/auth/sign-in/email-otp); the answer carries the session token in the `set-auth-token` header. Send it as `Authorization: Bearer <token>`. Errors are `{ "error": "<text for people>" }`.',
      },
      servers: [{ url: 'https://worshiphub.jssoriao.dev' }],
      components: {
        securitySchemes: {
          bearerAuth: { type: 'http', scheme: 'bearer', description: 'The session token from the `set-auth-token` header of the sign-in answer.' },
          sessionCookie: { type: 'apiKey', in: 'cookie', name: 'worship-hub.session_token', description: 'The web app signs in with this cookie instead.' },
        },
      },
      security: [{ bearerAuth: [] }, { sessionCookie: [] }],
    },
  })) as unknown as Document
  const auth = await authSpec()
  const paths: Paths = { ...ours.paths, ...auth.paths }
  // names, public operations, and one group for sign-in
  for (const [path, item] of Object.entries(paths)) {
    for (const method of Object.keys(item)) {
      if (!(METHODS as readonly string[]).includes(method)) delete item[method]
    }
    // Better Auth documents both GET and POST for some reads; the apps use the first
    const keep = path.startsWith('/api/auth/') ? Object.keys(item).slice(0, 1) : Object.keys(item)
    for (const method of Object.keys(item)) {
      if (!keep.includes(method)) delete item[method]
      else {
        const operation = item[method]
        const id = OPERATION_IDS[`${method.toUpperCase()} ${path}`]
        if (!id) throw new Error(`No operation name for ${method.toUpperCase()} ${path}: add it to OPERATION_IDS (openapi.ts)`)
        operation.operationId = id
        if (path.startsWith('/api/auth/')) operation.tags = ['auth']
        if (PUBLIC.has(id)) operation.security = []
        else delete operation.security
      }
    }
  }
  const sorted = Object.fromEntries(Object.entries(paths).sort(([a], [b]) => a.localeCompare(b)))
  const wanted = referenced(auth.paths, auth.schemas)
  const schemas = { ...Object.fromEntries([...wanted].map((name) => [name, auth.schemas[name]])), ...ours.components.schemas }
  return forGenerators({ ...ours, paths: sorted, components: { ...ours.components, schemas: Object.fromEntries(Object.entries(schemas).sort(([a], [b]) => a.localeCompare(b))) } }) as object
}
