import { handle, type MoverEnv } from './handler.ts'
export default { fetch: (request: Request, env: MoverEnv) => handle(request, env) } satisfies ExportedHandler<MoverEnv>
