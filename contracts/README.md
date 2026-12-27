# Contracts

What the native apps (and any other client) build against.

- `openapi.json`: the API's OpenAPI 3.1 description, generated from the real routes (`pnpm contract` in `apps/web`).
  Requests come from the validators the routes use; answers from `apps/web/src/api/contract.ts`. Only routes that
  have a `describeRoute` or a validator are listed: a route is part of the contract once it is described.
  `test/contract.test.ts` fails when the file is out of date, is not valid OpenAPI, or an answer no longer
  matches its schema.
- Never edit `openapi.json` by hand.
