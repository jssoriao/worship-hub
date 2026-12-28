/**
 * What the API answers, written as Zod so `contracts/openapi.json` can describe it (`pnpm contract`) and the
 * native apps can generate their clients from it. Requests are described by the validators the routes already use
 * (validate.ts); this file holds the answers, which the routes build from plain TypeScript types.
 *
 * Each schema is checked against the type the route really returns (`Checks` below): changing one without the
 * other fails `pnpm build`. `test/contract.test.ts` also parses real answers with these schemas.
 */
import { describeRoute, resolver, type DescribeRouteOptions } from 'hono-openapi'
import * as z from 'zod'
import type { AiJobRow, AiUsage, ArrangementInfo, JoinLinkRow, MemberRow, ServiceFull, ServiceSummary, SongAdminRow, SongRow } from './data.ts'
import type { Role } from '../shared/permissions.ts'

/** Every error answer: `error` is written for people to read. */
export const errorBody = z.object({ error: z.string() }).meta({ id: 'Error' })

export const song = z
  .object({
    id: z.string(),
    title: z.string(),
    artist: z.string().nullable(),
    /** the song's key, as written ("G", "F#m") */
    key: z.string().nullable(),
    bpm: z.number().nullable(),
    meter: z.number().nullable(),
    /** the song has stems to play */
    stems: z.boolean(),
  })
  .meta({ id: 'Song' })

const ServiceFields = {
  id: z.string(),
  /** YYYY-MM-DD, no time zone */
  date: z.string(),
  /** HH:MM, or null when the church has one service that day */
  time: z.string().nullable(),
  title: z.string().nullable(),
  notes: z.string().nullable(),
}

export const serviceSummary = z.object({ ...ServiceFields, songs: z.number() }).meta({ id: 'ServiceSummary' })

export const itemLink = z.object({ url: z.string(), label: z.string() }).meta({ id: 'ItemLink' })

/** Someone serving in an assignment: a member (`userId`) or a name typed in (`userId` null). */
export const itemPerson = z.object({ userId: z.string().nullable(), name: z.string() }).meta({ id: 'ItemPerson' })

export const serviceItem = z
  .object({
    id: z.string(),
    kind: z.enum(['song', 'item', 'header', 'assignment']),
    songId: z.string().nullable(),
    title: z.string(),
    /** the day's key, or null for the song's own */
    key: z.string().nullable(),
    songKey: z.string().nullable(),
    /** the song is archived: the line keeps its name, key and links, but nothing of the song is served */
    archived: z.boolean(),
    notes: z.string().nullable(),
    links: z.array(itemLink),
    people: z.array(itemPerson),
  })
  .meta({ id: 'ServiceItem' })

export const serviceFull = z.object({ ...ServiceFields, items: z.array(serviceItem) }).meta({ id: 'Service' })

/** `{ ok: true }`: what a delete or a switch answers. */
export const okBody = z.object({ ok: z.literal(true) }).meta({ id: 'Ok' })

export const role = z.enum(['member', 'editor', 'admin', 'owner']).meta({ id: 'Role' })

export const songAdmin = song
  .extend({
    /** when it was archived, or null */
    archivedAt: z.string().nullable(),
    /** the name of who archived it */
    archivedBy: z.string().nullable(),
    /** what the song has: stems in the database, the other two are files in R2 */
    has: z.object({ stems: z.boolean(), analysis: z.boolean(), chart: z.boolean() }),
  })
  .meta({ id: 'AdminSong' })

export const member = z
  .object({
    id: z.string(),
    userId: z.string(),
    name: z.string(),
    email: z.string(),
    role,
    joined: z.string(),
    /** ISO times, null when not known yet */
    lastSignIn: z.string().nullable(),
    lastActive: z.string().nullable(),
  })
  .meta({ id: 'Member' })

export const joinLink = z
  .object({ id: z.string(), role, singleUse: z.boolean(), createdBy: z.string().nullable(), createdAt: z.string(), expiresAt: z.string(), uses: z.number() })
  .meta({ id: 'JoinLink' })

export const arrangementInfo = z.object({ id: z.string(), name: z.string(), owner: z.string(), ownerName: z.string(), updated: z.string() }).meta({ id: 'ArrangementInfo' })

/** An arrangement: the app's own document (sections, blocks, ...) plus these fields, which the server sets. */
export const arrangement = z
  .looseObject({ id: z.string(), song: z.string(), name: z.string(), owner: z.string(), updated: z.string(), sections: z.array(z.unknown()), blocks: z.array(z.unknown()) })
  .meta({ id: 'Arrangement' })

export const analysisVersion = z.object({ file: z.string(), savedAt: z.string(), savedBy: z.string() }).meta({ id: 'AnalysisVersion' })

/** The church's credit use this month, in cents. */
export const aiUsage = z
  .object({
    /** "2026-11", per UTC calendar month */
    month: z.string(),
    plan: z.object({ id: z.enum(['free', 'team']), name: z.string() }),
    limitCents: z.number(),
    usedCents: z.number(),
    remainingCents: z.number(),
    platform: z.object({ capCents: z.number(), usedCents: z.number(), paused: z.boolean() }),
  })
  .meta({ id: 'AiUsage' })
export const aiJob = z
  .object({
    id: z.string(),
    piece: z.string(),
    status: z.string(),
    seconds: z.number(),
    estimatedCents: z.number(),
    actualCents: z.number().nullable(),
    createdAt: z.string(),
    by: z.string().nullable(),
    song: z.string().nullable(),
  })
  .meta({ id: 'AiJob' })
export const aiEstimate = z
  .object({
    items: z.array(z.object({ piece: z.string(), workflow: z.string(), provides: z.array(z.string()), cents: z.number(), afterStems: z.boolean() })),
    totalCents: z.number(),
    remainingCents: z.number(),
    fits: z.boolean(),
    /** why it does not fit: the church's month, or all churches together */
    reason: z.enum(['church', 'platform']).nullable(),
  })
  .meta({ id: 'AiEstimate' })

/** What a join link says before anyone signs in. */
export const joinInfo = z.object({ church: z.string(), role, singleUse: z.boolean() }).meta({ id: 'JoinInfo' })

/**
 * `stems/manifest.json` of a song: its stems, the download qualities and the music facts. A file written by `songs:publish`,
 * so it may carry more than this (what it was made from, `src`): clients keep what they know and ignore the rest. `file` is relative to the
 * manifest (URL-encoded). A tier's files are at `<tier>/<file>` next to the manifest, except "original", which sits
 * beside it; `?v=<hash>` on a file's address fingerprints it (long caching is safe).
 */
export const stemManifest = z
  .looseObject({
    title: z.string().optional(),
    stems: z.array(
      z.looseObject({
        file: z.string(),
        name: z.string().optional(),
        group: z.string().optional(),
        /** the combined stem of its group; the other stems of the group are its parts and never play together with it */
        mix: z.boolean().optional(),
        /** the waveform, bytes 0..255 */
        peaks: z.array(z.number()).optional(),
        /** the file's fingerprint per quality, `{ standard: "ab12…", original: "…" }` */
        v: z.record(z.string(), z.string()).optional(),
      }),
    ),
    tiers: z.array(z.looseObject({ id: z.string(), bytes: z.number().optional() })).optional(),
    music: z
      .looseObject({
        key: z.string().optional(),
        bpm: z.number().optional(),
        meter: z.number().optional(),
        /** milliseconds */
        beats: z.array(z.number()).optional(),
        /** indexes into `beats` */
        downbeats: z.array(z.number()).optional(),
        sections: z.array(z.object({ t: z.number(), label: z.string() })).optional(),
      })
      .optional(),
  })
  .meta({ id: 'StemManifest' })

const ms = z.number().describe('milliseconds')
/**
 * `analysis.json`: chords on the beat grid, sections and lyrics with a time per word, as stored. Times are
 * milliseconds. Rows are arrays to keep the file small; the comments say what each place holds.
 */
export const analysis = z
  .looseObject({
    v: z.literal(1),
    key: z.string().optional(),
    bpm: z.number().optional(),
    /** [time, beat in the bar]: 1 starts a bar */
    beats: z.array(z.tuple([ms, z.number()])),
    /** [start, end, basic, simple, complex, bass]: the chord at three levels of detail; bass is "" unless the bass note is not the root */
    chords: z.array(z.tuple([ms, ms, z.string(), z.string(), z.string(), z.string()])),
    /** [start, end, label] */
    sections: z.array(z.tuple([ms, ms, z.string()])),
    /** [start, end, words, places?]: a word is [text, start, end, doubt?] (doubt = the speech-to-text's score in percent when it was unsure); a place is [chord start, word index, letter index] */
    lines: z.array(
      z.tuple([ms, ms, z.array(z.tuple([z.string(), ms, ms, z.number().optional()])), z.array(z.tuple([ms, z.number(), z.number()])).optional()]),
    ),
    /** bars of chords with no words that go on one row of the Lyrics view */
    barsPerLine: z.union([z.literal(1), z.literal(2), z.literal(4)]).optional(),
    /** where the song changes key: [chord start, key]; chords count from that key until the next marker */
    keys: z.array(z.tuple([ms, z.string()])).optional(),
    /**
     * How the Lyrics view is laid out, when someone has edited it as text: ["h", label, section start | false] a heading,
     * ["c", [chord starts]] chords with no words, ["l", line index, [[chord start, word index, letter index]]] a sung line.
     */
    layout: z
      .array(z.union([z.tuple([z.literal('h'), z.string(), z.union([ms, z.literal(false)]).optional()]), z.tuple([z.literal('c'), z.array(ms)]), z.tuple([z.literal('l'), z.number(), z.array(z.tuple([ms, z.number(), z.number()]))])]))
      .optional(),
    /** an editor marked it finished: the apps draw the song's chart from it instead of chart.pro */
    chartReady: z.boolean().optional(),
  })
  .meta({ id: 'Analysis' })

type Responses = NonNullable<DescribeRouteOptions['responses']>
type ResponseSpec = Responses[keyof Responses]
/** `application/json` answer described by `schema`. */
export const json = (schema: z.ZodType, description = 'OK'): ResponseSpec => ({ description, content: { 'application/json': { schema: resolver(schema) } } })
/** An error answer. */
export const problem = (description: string): ResponseSpec => json(errorBody, description)
export const notFound = problem('Not found')
export const tooMany = problem('Too many tries: wait (see Retry-After) and try again')
/** Describes a route: its group, what it does, and what it answers. */
export const doc = (tag: string, summary: string, responses: Responses, extra: Partial<DescribeRouteOptions> = {}) => describeRoute({ tags: [tag], summary, responses, ...extra })
/** What the `church` middleware (tenant.ts) may answer before any route runs. */
export const churchErrors: Responses = {
  401: problem('Not signed in'),
  403: problem('Not a member of the active church, or the role may not do this'),
  409: problem('No active church: choose one first'),
}
/** `doc` for a route behind the `church` middleware: its answers plus 401, 403 and 409, unless it names its own. */
export const churchDoc = (tag: string, summary: string, responses: Responses, extra: Partial<DescribeRouteOptions> = {}) => doc(tag, summary, { ...churchErrors, ...responses }, extra)

/**
 * A file of a song, served from R2 (files.ts): bytes, with Range (206), conditional requests (304) and HEAD. `?v=<hash>`
 * is the file's fingerprint from the manifest: with it the answer never changes and may be kept for a year.
 */
export const fileDoc = (summary: string, ok: ResponseSpec) =>
  churchDoc(
    'files',
    summary,
    { 200: ok, 206: { description: 'The bytes asked for in `Range`' }, 304: { description: 'Unchanged since `If-None-Match`' }, 404: notFound, 416: { description: 'Range not satisfiable' } },
    {
      parameters: [
        { name: 'Range', in: 'header', required: false, description: 'for example bytes=0-1048575', schema: { type: 'string' } },
        { name: 'v', in: 'query', required: false, description: "the file's fingerprint (from the manifest)", schema: { type: 'string' } },
      ],
    },
  )
/** A binary answer. */
export const bytes = (contentType: string, description: string): ResponseSpec => ({ description, content: { [contentType]: { schema: { type: 'string', format: 'binary' } } } })

type Assert<T extends true> = T
type Same<A, B> = [A] extends [B] ? ([B] extends [A] ? true : false) : false
/** Compile-time proof that each schema describes the type its route returns. */
export type Checks = [
  Assert<Same<z.infer<typeof role>, Role>>,
  Assert<Same<z.infer<typeof member>, MemberRow>>,
  Assert<Same<z.infer<typeof joinLink>, JoinLinkRow>>,
  Assert<Same<z.infer<typeof arrangementInfo>, ArrangementInfo>>,
  Assert<Same<z.infer<typeof aiUsage>, AiUsage>>,
  Assert<Same<z.infer<typeof aiJob>, AiJobRow>>,
  Assert<Same<Omit<z.infer<typeof songAdmin>, 'has'>, SongAdminRow>>,
  Assert<Same<z.infer<typeof song>, SongRow>>,
  Assert<Same<z.infer<typeof serviceSummary>, ServiceSummary>>,
  Assert<Same<z.infer<typeof serviceFull>, ServiceFull>>,
]
