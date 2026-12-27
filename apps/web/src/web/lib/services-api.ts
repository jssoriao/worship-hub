/** The active church's services and setlists, through the typed API client. */
import { call, servicesApi } from './api'
import { forgetSaved, savedKey, withSaved } from './saved'
// The reads also keep what they load, and with no network give the saved copy (saved.ts), so a service and its set list
// open at church on a router with no internet. Changes (below) still need the network.
export const listServices = (churchId: string) => withSaved(savedKey.services(churchId), () => call(servicesApi.$get())).then((r) => r.value)
export type ServiceList = Awaited<ReturnType<typeof listServices>>
export type ServiceSummary = ServiceList['services'][number]
export const getService = (id: string) => withSaved(savedKey.service(id), () => call(servicesApi[':serviceId'].$get({ param: { serviceId: id } }))).then((r) => r.value)
export type ServiceFull = Awaited<ReturnType<typeof getService>>['service']
/** After a change: the saved copy is the new one (loaded again in the background), or gone with the service. */
const refreshSaved = (id: string) => void getService(id).catch(() => forgetSaved(savedKey.service(id)))
/** The first service on or after `from` (the person's own date) with its items; null when there is none. */
export const getNextService = (churchId: string, from: string) => withSaved(savedKey.nextService(churchId, from), () => call(servicesApi.next.$get({ query: { from } }))).then((r) => r.value)
export type ServiceItem = ServiceFull['items'][number]
export type ItemPerson = ServiceItem['people'][number]
/** The church's people by name (no email), to pick who serves (people who plan the service only). */
export const listPeople = () => call(servicesApi.people.$get())
export const createService = (input: { date: string; time?: string | null; title?: string | null; notes?: string | null }) => call(servicesApi.$post({ json: input }))
export const updateService = (id: string, patch: { date?: string; time?: string | null; title?: string | null; notes?: string | null }) =>
  call(servicesApi[':serviceId'].$patch({ param: { serviceId: id }, json: patch })).then((r) => (refreshSaved(id), r))
export const cloneService = (id: string, input: { date: string; time?: string | null }) => call(servicesApi[':serviceId'].clone.$post({ param: { serviceId: id }, json: input }))
export const deleteService = (id: string) => call(servicesApi[':serviceId'].$delete({ param: { serviceId: id } })).then((r) => (void forgetSaved(savedKey.service(id)), r))
/** One line sent when saving the setlist: a church song, a song to add to the list, or a plain line. */
export interface ItemDraft {
  id?: string
  kind: 'song' | 'item' | 'header' | 'assignment'
  songId?: string | null
  newSong?: { title: string; artist?: string | null; key?: string | null }
  title?: string | null
  key: string | null
  notes: string | null
  links: { url: string; label: string }[]
  /** only for a position: a member by `userId`, anyone else by `name` */
  people?: { userId?: string | null; name?: string }[]
}
export const saveItems = (id: string, items: ItemDraft[]) => call(servicesApi[':serviceId'].items.$put({ param: { serviceId: id }, json: { items } })).then((r) => (refreshSaved(id), r))
