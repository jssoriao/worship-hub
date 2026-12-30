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
- `theme-tokens.json`: the web theme's colours (Dark and Light) as plain hex plus alpha, converted from `apps/web/src/web/index.css` (`pnpm theme-tokens` in `apps/web` rewrites it; `test/theme-tokens.test.ts` fails when it is out of date). The iOS and Android tests compare their own colours with it and run the contrast pairs on its values; the apps keep the colours as constants and do not read the file at run time.
- Never edit `openapi.json` or `theme-tokens.json` by hand.
