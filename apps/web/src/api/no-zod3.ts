/**
 * Stands in for `zod-to-json-schema` in the Worker bundle (wrangler.jsonc `alias`). hono-openapi's schema converter imports it
 * lazily, only for Zod 3 schemas, and treats a failed import as "not installed"; this app uses Zod 4 only. Without the alias,
 * wrangler cannot bundle the Worker, because the package is not installed.
 */
throw new Error('zod-to-json-schema is not installed (only Zod 4 schemas are used)')
