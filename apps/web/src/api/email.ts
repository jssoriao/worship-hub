import * as z from 'zod'
export const EMAIL_MESSAGE = 'Enter a valid email address'
/** An email address as the API takes it: trimmed and lowercased, in the usual shape. */
export const emailAddress = z
  .string({ error: EMAIL_MESSAGE })
  .transform((v) => v.trim().toLowerCase())
  .pipe(z.string().max(254, EMAIL_MESSAGE).regex(/^[^\s@]+@[^\s@]+\.[^\s@]+$/, EMAIL_MESSAGE))
