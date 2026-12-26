/** The platform admin's Health page calls (/api/platform/*, a 404 for everyone else), through the typed client. */
import { call, platformApi } from './api'
export const loadErrors = () => call(platformApi.errors.$get())
export type ErrorList = Awaited<ReturnType<typeof loadErrors>>
export type ErrorGroup = ErrorList['groups'][number]
export const latestError = () => call(platformApi.errors.latest.$get())
/** `recount` (ms): count again whatever was counted before that. Ask again while `pending` is above 0. */
export const loadStorage = (recount?: number) => call(platformApi.storage.$get({ query: recount === undefined ? {} : { recount: String(recount) } }))
export type StorageReport = Awaited<ReturnType<typeof loadStorage>>
