# Worship Hub: hosting and auth plan

Decisions made so far. Update as things change.

Everything is church-neutral: Worker `worship-hub`, Neon project `worship-hub`, R2 bucket `worship-hub`, domain
`worshiphub.jssoriao.dev`. One site serves every church; a church is a tenant in the database, never part
of a resource name.

## Stack

| Concern | Choice | Notes |
|---|---|---|
| App hosting | Cloudflare (Workers static assets or Pages) | Vite PWA |
| Stem storage | Cloudflare R2 | Zero egress fees. About $0.015/GB-month, first 10 GB free |
| Frontend | Vite, React, react-router, Tailwind, shadcn/ui (Radix) | Light and Dark themes (default Dark, per-device setting); colours from brand variables, per-church white label |
| API + auth | Cloudflare Worker: Hono + Zod, Better Auth | Same origin as the app, so no CORS. Typed client (`hono/client`) |
| Database | Neon Postgres (standalone account, not via Vercel), database `worship_hub` | Drizzle schema and migrations for every table, Better Auth's included. Free tier scales to zero after 5 min idle |
| Email | Resend | Sending subdomain `mail.jssoriao.dev` |
| IaC | `wrangler.jsonc` | Neon and Resend are one-time manual setup, documented here |
| Domain | `worshiphub.jssoriao.dev` | Registrar stays GoDaddy. DNS moves to Cloudflare (Free plan). A product domain can replace this later if the app is sold |

## Why these

- Stems are large (about 200 MB per song). R2 has no egress fees, so repeated loads cost nothing.
- Avoided SST and Pulumi community providers (Neon, Resend) because of maintenance risk. Wrangler is maintained by Cloudflare.
- Avoided Vercel for stems: Hobby plan is non-commercial and bandwidth is capped.
- Avoided Cognito: wanted a provider that can move with the product if it is sold later.
- Neon over Supabase: Supabase free projects pause after a week of inactivity and need a manual restore.

## Auth model

- Better Auth, emailed 6-digit code only (email OTP plugin). Started as a magic link, but a link that signs in on GET gets burned by mail scanners, and a confirm tap was an extra step. The code is typed in the same tab, so it also works when the email is on another device. 10-minute expiry, 3 wrong guesses kill the code.
- Invite-only: no open sign-up. The `users` table is the allowlist; `members` rows say which church and role.
  The one way to a new account at sign-in is a join link: the address must have opened a working link in
  the last 30 minutes (`join_requests`; Better Auth's user create hook refuses every other address).
- A church is a Better Auth organization (organization plugin). Churches are added only by the CLI
  (`pnpm churches add`); people by the CLI (`pnpm members add --church --role`), the Members page, or a
  join link (one person: once, 3 days; shared: 1 day; role up to admin). Nobody creates a church in the app. The Worker closes every organization endpoint except set-active, list,
  get-active-member(-role) and has-permission.
- After sign-in the person lands in their (earliest) church (`session.activeOrganizationId`, set by a
  session-create hook). Someone in several churches gets a switcher in the sidebar; the device remembers
  the last one. Switching reloads at Practice, so nothing of the other church stays open.
- Roles are permission bundles (`apps/web/src/shared/permissions.ts`, `createAccessControl`); code asks
  `can(role, { content: ['edit'] })`, never compares role names:
  member (plays, own arrangements), editor (+ chords, lyrics, sections, charts, song details, any
  arrangement), admin (+ add and archive songs, manage members and editors), owner (+ church settings,
  grant admin/owner).
- Platform super admin: `users.platform_admin` (set by `pnpm members platform-admin`, never by a client).
  Only they run Music.AI (`songs:analyse` checks it) and manage any church (the CLI). It does not
  bypass church membership in the Worker: to open a church's songs they must also be its member.
- The Worker never trusts a role from the cookie: it reads the `members` row (memoised 30 s per isolate,
  positive answers only), so a removed member loses song access within 30 s.
- Always answer "if that email is registered, we sent a code" so membership does not leak.
- Asking for a code needs a Cloudflare Turnstile token (Better Auth's captcha plugin, on `/email-otp/send-verification-otp` only), so scripts cannot make the site send mail; plus Better Auth's limit of 30 a 10 minutes per network address (a church shares one). The native apps cannot run the widget: they ask through `POST /api/auth/app/request-code` (`apps/web/src/api/signin.ts`), which has no captcha and the same limits, so Turnstile only slows casual abuse on the web page. Per address: one code a minute and 5 an hour (SHA-256 of the email); 300 sign-in emails a day (`apps/web/src/api/limits.ts`).
- Short link expiry (about 10 min), single use, rate limited per email and IP.
- Long sessions (about 30 days). httpOnly, Secure, SameSite cookies.
- Neon connection string and secrets live in Worker secrets, never in `VITE_*` vars. The Worker connects as
  `worship_hub_worker`, a role with data access only; the owner login is only for migrations and scripts.
- Optional later: Google sign-in, only for emails already in the allowlist.

## Songs and files (per church)

Songs belong to one church, because each church edits its own lyrics, chords and sections. Only the stems
(large, and the same audio) can be shared: a song row has an optional `audio_id`, and every row with the same id uses
the files at `library/<audioId>/stems/`. Neon holds the relational data:
- `songs(id, organization_id, title, artist, music_key, bpm, meter, has_stems, audio_id, created_by, created_at, updated_at)`,
  title unique per church; `audio_id` null = the stems are still in the song's own folder. The song list (`GET /api/songs/index.json`) is a query, scoped to the active church.
- `arrangements(id, song_id, owner_id, name, data jsonb, ...)`, scoped to the church through its song.
- Tables are plural and snake_case (`apps/web/src/db/schema`); TypeScript names are camelCase.
- Ids are `<prefix>_<24 random [0-9a-z]>` (nanoid, about 124 bits) for every table, Better Auth's included (`apps/web/src/shared/ids.ts`). `?song=` in the address is the song's id without its prefix.
R2 holds the files. Per church, under one prefix per song: `churches/<churchId>/songs/<songId>/` with
`chart.pro`, `analysis.json`, `analysis/history/<time>.json` (and, for a song with a null `audio_id`, the stems below).
The stems of a song with an audio id: `library/<audioId>/stems/manifest.json`, `stems/<file>` (original),
`stems/standard/<file>`, `stems/saver/<file>`. The shared manifest holds audio facts only (stems, groups, qualities,
peaks, fingerprints, beat grid); anything a church edits is in its own `analysis.json`. `pnpm songs:share` gives another
church a row with the same audio id and copies only the small files. Deleting a song or church keeps shared stems while
another song row uses them. A person in two churches who saves the same audio offline in both stores it twice (the cache is keyed by song URL). URLs stay `/api/songs/<songId>/...`: the
church comes from the session, never the URL. Before building any key the Worker checks that the song
belongs to the member's active church (404 otherwise, the same as missing); keys are built only from
validated ids (`apps/web/src/api/keys.ts`), so no path can leave the song's prefix. Audio is keyed by file name only
and groups live in the manifest, so regrouping never moves or re-uploads audio.
Saved-offline songs are kept per device in Cache Storage, keyed by URL (`apps/web/src/web/lib/audio-cache.ts`).
The library URL carries `?church=<id>` so the offline copy of the list is per church. Signing out clears it.
How the data got here from the single-church layout: docs/infra.md, History.
Existing stems were moved to the shared layout on 2026-12-03 by a temporary mover Worker inside Cloudflare (docs/infra.md, History); the mover and its `audio:migrate` driver were removed afterwards (they are in the git history). Songs whose row has no `audio_id` (old dev data) are still served from their own folder.

## Build order

1. Host the PWA and stems (R2 + Worker), custom domain. Done and live. Real-phone testing: iPhone Safari partly checked; Android not yet.
2. Auth: Better Auth + Neon + Resend, gate song routes, seed members. Done and live.
3. CI: checks on PRs (`pnpm lint`, `pnpm build`, `pnpm test`) are live. Deploy on `main` (`.github/workflows/deploy.yml`): checks, `pnpm db:migrate --target prod`, `pnpm cf:deploy`, `pnpm smoke`, rollback if the smoke test fails. See docs/infra.md, Deploy.
3b. Multi-tenancy (churches, songs in Neon, id based R2 layout) and church-neutral names. Done and live (2026-11-12).
3c. Stack refactor (#21): one `src/` tree, Hono + Zod, Drizzle, typed client, shadcn/ui, sidebar layout,
    white label, prefixed ids. Done and live (2026-11-13; docs/infra.md, History).
4. Admin: member management page, then song upload (presigned PUT to R2, peaks precomputed).
5. Church features: chord and lyric charts (done: ChordPro charts, Music.AI analysis with in-app editing); services, lineups, volunteer assignments (not started).

## Personal accounts and splitting (planned, Dec 2026)

So that anyone can install the apps and use them (see `docs/native-apps.md`, "Where songs come from"):

- **A personal account is a church with one member** (an organization marked personal, the person its owner). Tenancy,
  permissions, offline saving and credits then work unchanged; the switcher shows it as "My Songs".
- **Open sign-up for personal accounts only** (churches are still added by the CLI and joined by invite or link). The
  emailed code as today, with the existing per-address, per-IP and daily limits, plus limits on how many personal
  accounts are made per IP and per day.
- **Deleting your account**, in the apps and on the web (the App Store requires it in the app once people can sign up):
  - your personal church (My Songs) and everything in it go with you;
  - in a church where you are the only member, the church is deleted too;
  - in a church with other members where you are the only owner, you must first make someone else an owner;
  - in a church that has another owner (or where you are not an owner), you leave and the church stays.
- **Songs belong to a church, never to a person.** Joining a church does not bring your songs into it, and leaving one
  does not take its songs with you; My Songs stays yours, apart from every church.
- **Nothing is shared into a new personal account or church.** Only the platform admin shares songs between churches
  (`pnpm songs:share`), as today.
- **Splitting** with a stem-splitting service: the server holds the key, creates the job, hands the app the private
  upload URL (the audio goes from the phone straight to the service, not through the Worker), starts it, polls it, and
  copies the results into R2 inside Cloudflare. It is charged to the account's AI credits (`ai_jobs`, the monthly limit
  and the platform cap); a failed job costs nothing. What a job gives (tried on a 5:35 song, Dec 2026):
  - Stems only: no beats, chords, key or tempo. A split song has no analysis; beats and the chart come from the person.
  - Six stems (vocals, drums, bass, guitar, piano, other), each as AAC in M4A (44.1 kHz stereo, about 180 kbps, about 7.5
    MB for that song) and 24-bit WAV (about 89 MB each). Links last 5 minutes (ask for the job again), files 24 hours.
  - No drum parts (kick, snare, toms, cymbals), ever (decided Dec 2026; production's were deleted): practice and
    rehearsal use the combined drums; parts matter for recording work. Guitar parts are still wanted (different
    players), but this service gives one guitar stem.
  - Keep the M4A as the song's audio, never the WAV (ten times the space), and do not convert it: no server runs ffmpeg.
    The players learn to stream M4A (AAC) as they stream MP3 (the web indexes MP4 sample tables as it indexes MP3
    frames; iOS plays AAC already; Android the same as the web). MP3 tiers stay for songs published from the maintainer's
    Mac, where ffmpeg runs.
- **Open**: how much a personal account may store on the server (stems cost R2 space; the budget is about $5 a month),
  and how people buy credits (no billing provider yet).

## Open items

- DNS is on Cloudflare already (done). The old webapp records were removed and no email records exist.
- Resend domain verification (SPF, DKIM, DMARC) for `mail.jssoriao.dev`.
- Admin page for churches (today: CLI only; members are managed in the app) and a church settings page for branding (today: `pnpm churches theme`).
- Verify current free-tier terms for R2, Neon, Resend before relying on them.
