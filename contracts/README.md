# Contracts

What the native apps (and any other client) build against.

- `openapi.json`: the API's OpenAPI 3.1 description, generated from the real routes (`pnpm contract` in `apps/web`).
  Requests come from the validators the routes use; answers from `apps/web/src/api/contract.ts` (`doc` / `churchDoc` on
  each route; `OPERATION_IDS` in `src/api/openapi.ts` names every operation, which the generated clients use as function
  names). `/api/auth` comes from Better Auth's own description, cut down to the endpoints in `AUTH_PATHS`. Platform admin
  and local development routes are left out. `test/contract.test.ts` fails when the file is out of date, is not valid
  OpenAPI, a route of the app is not described, or an answer no longer matches its schema.
- Sign-in: the web asks for a code with `POST /api/auth/email-otp/send-verification-otp` (behind a captcha), the native
  apps with `POST /api/auth/app/request-code`; then `POST /api/auth/sign-in/email-otp`; the answer's
  `set-auth-token` header is the session token, sent as `Authorization: Bearer <token>` (web keeps its cookie).
- Song files (`stems/manifest.json`, stems, `chart.pro`, `analysis.json`) support Range and `?v=<fingerprint>`; the
  manifest says where each stem lives (`<tier>/<file>` next to it).
- Never edit `openapi.json` by hand.
