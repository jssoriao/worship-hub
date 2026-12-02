/**
 * The mover: a temporary Worker that moves stems inside the bucket, so nothing big passes through a
 * laptop. It copies a song's legacy stems (churches/<org>/songs/<song>/stems/) to the shared audio folder
 * (library/<audio>/stems/) and later deletes the legacy ones. `pnpm audio:migrate` drives it with small
 * JSON requests. Every route is a POST with `Authorization: Bearer <MOVER_TOKEN>`; prefixes are checked
 * here too, so a wrong call cannot touch anything but stems.
 */
export interface MoverEnv {
  FILES: R2Bucket
  MOVER_TOKEN: string
}
const LEGACY = /^churches\/org_[0-9a-z]{24}\/songs\/song_[0-9a-z]{24}\/stems\/$/
const SHARED = /^library\/aud_[0-9a-z]{24}\/stems\/$/
const MAX_BATCH = 20
const json = (body: unknown, status = 200) => Response.json(body, { status })
const bad = (message: string) => json({ error: message }, 400)
/** Compares two secrets without leaking where they differ (hash both, then XOR the digests). */
async function sameSecret(a: string, b: string): Promise<boolean> {
  const enc = new TextEncoder()
  const [x, y] = await Promise.all([crypto.subtle.digest('SHA-256', enc.encode(a)), crypto.subtle.digest('SHA-256', enc.encode(b))])
  const u = new Uint8Array(x)
  const v = new Uint8Array(y)
  let diff = 0
  for (let i = 0; i < u.length; i++) diff |= u[i] ^ v[i]
  return diff === 0
}
async function listAll(bucket: R2Bucket, prefix: string): Promise<{ key: string; size: number }[]> {
  const out: { key: string; size: number }[] = []
  let cursor: string | undefined
  do {
    const page = await bucket.list({ prefix, cursor })
    for (const o of page.objects) out.push({ key: o.key, size: o.size })
    cursor = page.truncated ? page.cursor : undefined
  } while (cursor)
  return out
}
const limitOf = (value: unknown): number => (typeof value === 'number' && Number.isInteger(value) && value >= 1 ? Math.min(value, MAX_BATCH) : MAX_BATCH)
export async function handle(request: Request, env: MoverEnv): Promise<Response> {
  if (request.method !== 'POST') return json({ error: 'POST only' }, 405)
  const token = /^Bearer (.+)$/.exec(request.headers.get('Authorization') ?? '')?.[1]
  if (!env.MOVER_TOKEN || !token || !(await sameSecret(token, env.MOVER_TOKEN))) return json({ error: 'Unauthorized' }, 401)
  let body: Record<string, unknown>
  try {
    body = (await request.json()) as Record<string, unknown>
  } catch {
    return bad('JSON body expected')
  }
  const route = new URL(request.url).pathname
  if (route === '/list') {
    const prefix = body.prefix
    if (typeof prefix !== 'string' || !(LEGACY.test(prefix) || SHARED.test(prefix))) return bad('prefix must be a song stems folder or an audio stems folder')
    return json(await listAll(env.FILES, prefix))
  }
  if (route === '/copy') {
    const { from, to } = body
    if (typeof from !== 'string' || !LEGACY.test(from)) return bad('from must be a legacy song stems folder')
    if (typeof to !== 'string' || !SHARED.test(to)) return bad('to must be an audio stems folder')
    const limit = limitOf(body.limit)
    const have = new Map((await listAll(env.FILES, to)).map((o) => [o.key, o.size]))
    const source = await listAll(env.FILES, from)
    const todo = source.filter((o) => have.get(to + o.key.slice(from.length)) !== o.size)
    let copied = 0
    for (const o of todo.slice(0, limit)) {
      const file = await env.FILES.get(o.key)
      if (!file) continue
      await env.FILES.put(to + o.key.slice(from.length), file.body, { httpMetadata: file.httpMetadata, customMetadata: file.customMetadata })
      copied++
    }
    return json({ copied, skipped: source.length - todo.length, remaining: Math.max(0, todo.length - limit) })
  }
  if (route === '/delete') {
    const { prefix } = body
    if (typeof prefix !== 'string' || !LEGACY.test(prefix)) return bad('prefix must be a legacy song stems folder')
    const files = await listAll(env.FILES, prefix)
    const batch = files.slice(0, limitOf(body.limit))
    if (batch.length > 0) await env.FILES.delete(batch.map((o) => o.key))
    return json({ deleted: batch.length, remaining: files.length - batch.length })
  }
  return json({ error: 'Not found' }, 404)
}
