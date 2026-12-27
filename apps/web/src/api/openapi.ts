/** The API's OpenAPI document, built from the real app's routes (see contract.ts). */
import { generateSpecs } from 'hono-openapi'
import { createApp } from './app.ts'

export async function buildSpec(): Promise<object> {
  // the routes are only read, never called, so no request context is needed
  const app = createApp(async () => {})
  return generateSpecs(app, {
    // the songs' index.json and the like are API routes, not static files
    excludeStaticFile: false,
    // a failed request check answers { error } like every other error (validate.ts)
    defaultValidationErrorResponse: {
      description: 'The request is not valid',
      content: { 'application/json': { schema: { type: 'object', properties: { error: { type: 'string' } }, required: ['error'] } } },
    },
    documentation: {
      openapi: '3.1.0',
      info: { title: 'Worship Hub API', version: '1.0.0', description: 'One church per request: the church is the active church of the session, never part of the path.' },
      servers: [{ url: 'https://worshiphub.jssoriao.dev' }],
    },
  })
}
