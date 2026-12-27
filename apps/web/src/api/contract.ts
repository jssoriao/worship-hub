/**
 * What the API answers, written as Zod so `contracts/openapi.json` can describe it (`pnpm contract`) and the
 * native apps can generate their clients from it. Requests are described by the validators the routes already use
 * (validate.ts); this file holds the answers, which the routes build from plain TypeScript types.
 *
 * Each schema is checked against the type the route really returns (`Checks` below): changing one without the
 * other fails `pnpm build`. `test/contract.test.ts` also parses real answers with these schemas.
 */
import { resolver, type DescribeRouteOptions } from 'hono-openapi'
import * as z from 'zod'
import type { ServiceFull, ServiceSummary, SongRow } from './data.ts'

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

type Responses = NonNullable<DescribeRouteOptions['responses']>
type ResponseSpec = Responses[keyof Responses]
/** `application/json` answer described by `schema`. */
export const json = (schema: z.ZodType, description = 'OK'): ResponseSpec => ({ description, content: { 'application/json': { schema: resolver(schema) } } })
/** An error answer. */
export const problem = (description: string): ResponseSpec => json(errorBody, description)
/** What the `church` middleware (tenant.ts) may answer before any route runs. */
export const churchErrors: Responses = {
  401: problem('Not signed in'),
  403: problem('Not a member of the active church, or the role may not do this'),
  409: problem('No active church: choose one first'),
}

type Assert<T extends true> = T
type Same<A, B> = [A] extends [B] ? ([B] extends [A] ? true : false) : false
/** Compile-time proof that each schema describes the type its route returns. */
export type Checks = [
  Assert<Same<z.infer<typeof song>, SongRow>>,
  Assert<Same<z.infer<typeof serviceSummary>, ServiceSummary>>,
  Assert<Same<z.infer<typeof serviceFull>, ServiceFull>>,
]
