/**
 * Writes the API's OpenAPI description to `contracts/openapi.json` (repo root), for the native apps' generated clients.
 * `pnpm contract` rewrites it; `test/contract.test.ts` fails when the file is out of date.
 */
import { writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { buildSpec } from '../api/openapi.ts'

const file = resolve(import.meta.dirname, '../../../../contracts/openapi.json')
await writeFile(file, `${JSON.stringify(await buildSpec(), null, 2)}\n`)
console.log(`wrote ${file}`)
