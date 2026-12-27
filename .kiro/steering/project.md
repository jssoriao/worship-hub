# Worship Hub: project context

Church web app for worship teams, starting with a stem player: load a song's stems, play them in
sync, and mute/solo/adjust volume per stem. It grows into a full church app: chord and lyric
charts, services and lineups, and volunteer assignments per instrument or role.
It is multi-tenant: one site serves every church; a church is a tenant (a Better Auth organization).

Naming: everything is church-neutral. Repo and package `worship-hub`, Worker `worship-hub`, R2 bucket
`worship-hub`, Neon project `worship-hub`, domain `worshiphub.jssoriao.dev`. Church names appear only
as tenant data in the database, never in code, docs or resource names. The in-app name is
"Worship Hub".

## Repo layout
Everything TypeScript (web app, Worker API, CLI, tests, `package.json`, tsconfigs, `wrangler.jsonc`, `.oxlintrc.json`, `.dev.vars`,
`.prod.vars`, `songs/`, `.wrangler/`) lives in `apps/web/`: run `pnpm` there. Paths below that start with `apps/web/` are inside it.
Native apps go in `apps/ios` and `apps/android`. `docs/`, `.github/` (workflows run in `apps/web`) and `.kiro/` stay at the root.

## Stack
- Vite 8 + React 19 + TypeScript 7, Tailwind v4, shadcn/ui (Radix, lucide icons), react-router, vite-plugin-pwa, JSZip. pnpm, Node 22 via fnm.
- Design system: tokens in `apps/web/src/web/index.css` (`bg-background`, `bg-card`, `text-muted-foreground`,
  `bg-primary`, `ring-ring`, `text-highlight`, ...) all derived from four brand variables (`--brand`, `--brand-2`,
  `--brand-foreground`, `--brand-hue`); utilities `bg-app` (navy page with brand glows), `surface-glass` (cards),
  `bg-brand-gradient` (main action). Dark only. White label: a church's colours, app name and logo live in
  `organizations.metadata` (`{ theme: { brand, brand2, appName } }`) and `organizations.logo`, set with
  `pnpm churches theme <slug> ...`; `apps/web/src/shared/theme.ts` validates them and fixes contrast, `apps/web/src/web/lib/theme.ts`
  applies them. shadcn components in `apps/web/src/web/components/ui/` (`components.json`, alias `@/` = `apps/web/src/web`; the
  registry now imports `cn` from shadcn's own `cn` package: we keep `@/lib/utils`, so fetch sources with
  `pnpm dlx shadcn@<pinned> view <name>` and point the import there). Local changes to ui/ files are marked
  "adapted" (pill buttons with the brand gradient, `type="button"` by default, glass cards, readable destructive
  alert). Copied code is listed in `THIRD_PARTY_NOTICES.md`. Player visuals stay custom, on the tokens.
- UI principle: compact first. The people using it are not technical, so desktop pages stay dense and simple (small controls, one-line rows, few
  clicks). Phones will get their own design later (larger text and controls, not a shrunk copy of desktop); until then work targets desktop.
- MIDI (`/midi`, `apps/web/src/web/pages/MidiPage.tsx`), for everyone, in the sidebar after Services: play a MIDI keyboard (Web MIDI, `apps/web/src/web/lib/midi-input.ts`;
  not Safari) or the on-screen keys, see the keys (`components/PianoKeys.tsx`) and the chord they make (`apps/web/src/web/lib/chord-detect.ts`), look up a
  chord's keys, and open a .mid file from the computer and play it (in-repo reader `apps/web/src/web/lib/midi.ts`). Sound: a small Web Audio synth
  (`apps/web/src/web/lib/synth.ts`), can be muted for the keyboard. Nothing is uploaded. Playing the keyboard leaves Practice playing; a file stops it.
- Arrange is owner-only for now (not ready for others): `PAGES[].owner` + `pageShown` (`apps/web/src/web/lib/pages.ts`) hide its
  sidebar and Home link, and `/arrange` shows Not found to anyone but an owner (UI only; its API is unchanged).
- Songs are never deleted by the app, only ARCHIVED (`songs.archived_at/archived_by`; permission `song:archive`, admins and
  owners): the admin Songs page (`/manage-songs`, `SongsAdminPage`, `GET /songs/admin.json` = every song incl. archived, with
  `has: {stems, analysis, chart}` from `has_stems` and two R2 `head`s) archives and restores; archived songs are absent
  from `/songs/index.json` and `songBelongs` (so every route about them answers not found) and keep their title
  (a new song with it gets "in the archive"). A real delete is `pnpm songs:delete` (platform admin, typed title,
  `apps/web/src/cli/lib/song-delete.ts`; it keeps shared stems while another song row uses them); `songs:publish` refuses an archived song. Regenerating AI data costs credits, so the app
  also never deletes parts of a song.
- Health (`/platform/health`, `apps/web/src/web/pages/HealthPage.tsx`), platform admin only (`users.platform_admin`, not church roles; church admins and owners get nothing, no church version yet): one check, `platformAdmin` in `apps/web/src/api/tenant.ts`, in front of everything under `/api/platform/*` (`apps/web/src/api/platform.ts`), reads the user's row from the database on every request and answers anyone else 404 "not found". It opens no church data. Sidebar: `PAGES[].platform` + `pageShown({platformAdmin})`, its own group below the admin pages, never on Home; `usePlatformAdmin` (session flag, cosmetic only) and a red dot (`useUnseenErrors`, last visit kept per device in localStorage, `apps/web/src/web/lib/platform.ts`). Errors: `onError` in `app.ts` and failed sign-in emails (`auth.ts`) call `recordError` (`apps/web/src/api/errors.ts`): one console JSON line always, one `error_events` row (table `apps/web/src/db/schema/health.ts`, kinds mail/database/storage/other, no message, person, body or secret; ids and join tokens replaced in the route) written after the answer through `Deps.defer` (the pool stays open for it), failures only logged, database-unreachable errors only logged, at most 20 rows a minute per isolate, rows older than 30 days deleted when errors are listed or recorded. An R2 failure on a file without a Range header is now a 500 (recorded), not a 416. Storage (`apps/web/src/api/storage.ts`, `platform-data.ts`): per church songs (active/archived), own bytes and stems used; shared `library/<audioId>/` counted once overall with who shares them. Sizes come from stems manifests (`tiers[].bytes`, only tiers whose first file `head`s ok) plus `head` of `analysis.json` and `chart.pro`; analysis history is not counted (about 0.05% of the bucket); no listing. At most 24 R2 calls per request, counts cached 6 h in `platform/storage-cache.json`, `pending` > 0 means ask again (the page does). Request graphs and full logs stay in Cloudflare (links on the page). `apps/web/src/api/platform-data.ts` is the exception to "data.ts is the only SQL": cross-church counts and names for this page only.
- Music.AI credits (`musicai:run`, owners only for now): per church a monthly limit in cents (its plan's allowance, `church_plans` + `apps/web/src/shared/plans.ts`: free $0, team $20 of a $25 plan, no billing provider yet; `ai_limits` overrides) and a
  cap over all churches (`app_settings` key `ai.platformCapCents`, default $30), months are UTC; a ledger `ai_jobs`
  (piece, workflow, seconds, estimated and actual cents, status reserved/running/succeeded/failed/cancelled; failed and
  cancelled do not count). `data.reserveAi` checks and holds the estimate under one advisory lock; `settleAiJob`;
  `aiUsage`; `listAiJobs`; scripts `pnpm ai usage|jobs|limit|cap|actual`. Pieces and per-minute rates (the dashboard's estimates; `planJobs` picks the jobs):
  `apps/web/src/shared/ai-pieces.ts`. `/api/church/ai` (GET usage + jobs; POST /estimate {pieces, seconds}); `AiCredits` card on the
  Songs page. No Music.AI call exists yet (next: a fake Music.AI server, then the job pipeline).
- Layout: `AppSidebar` (app name, church switcher, pages from `apps/web/src/web/lib/pages.ts` with no "Pages" label; the admin pages (Arrange, owners only for now, and Members) sit under a separator below the others and the separator only shows to people who see any of them; account with sign-out;
  folds to icons on desktop, a drawer on phones). No top bar: every page starts with `PageHeader` (sidebar toggle,
  title, the page's controls; the church is named once, in the sidebar). The play bar is drawn by Practice into a dock at the bottom
  (`apps/web/src/web/lib/player-slot.ts`, App.tsx), so the compact player stays on every page while a song is open.
- Cloudflare: Workers (static assets + a Hono API), R2 (files), wrangler 4 pinned. Neon Postgres, Drizzle.
  Better Auth (email OTP + organization plugins) + Resend (emailed 6-digit code, invite only).
  See `docs/plan.md` (decisions) and `docs/infra.md` (every external resource with create/delete
  commands and the history of migrations; keep it current).
- `pnpm build` (tsc + vite), `pnpm lint` (oxlint), `pnpm test` (vitest; PGlite for the database and a
  fake R2 in `test/`).

## Tenancy and data
- Neon, through **Drizzle** (`apps/web/src/db/schema/`, migrations in `apps/web/src/db/migrations`, made by `pnpm db:generate`,
  applied by `pnpm db:migrate`). snake_case columns, plural tables: Better Auth's `users` (`platform_admin`),
  `sessions`, `accounts`, `verifications`, `organizations` (church), `members` (person, church, role),
  `invitations`, `rate_limits`; the app's `songs` (per church: title unique per church, artist, key, bpm,
  meter, has_stems, audio_id) and `arrangements` (per song, owner, `data` jsonb). Better Auth uses its Drizzle adapter
  (`usePlural`); `apps/web/test/auth-schema.test.ts` checks the tables match its options. Ids are `<prefix>_<24 random [0-9a-z]>` for every table, Better Auth's included (`apps/web/src/shared/ids.ts`: nanoid; `user_`, `sess_`, `org_`, `mem_`, `song_`, `arr_`, ...; Drizzle `$defaultFn` and Better Auth `generateId`). The address bar shows them without the prefix (`?song=<24 chars>`, `apps/web/src/web/lib/address.ts`).
- R2: the per-church files of a song under `churches/<churchId>/songs/<songId>/`: `chart.pro`, `analysis.json`,
  `analysis/history/<time>.json`. The stems (`stems/manifest.json`, `stems/<file>` (original), `stems/standard|saver/<file>`)
  of a song with `songs.audio_id` set live at `library/<audioId>/stems/...`, shared by every song row with that id; a
  song with a null `audio_id` still has them in its own folder (`churches/<churchId>/songs/<songId>/stems/`). URLs are
  always `/songs/<songId>/...`; the church always comes from the session, never the URL.
- Isolation lives in the Worker (a Hono app, `apps/web/src/api/app.ts`): the `church` middleware in
  `apps/web/src/api/tenant.ts` (session -> active church -> `members` row read from the database, memoised 30 s),
  then `songOwned` (`data.songBelongs(orgId, songId)`, which also gives the row's `audioId`) before any handler or key, then `apps/web/src/api/keys.ts` (`songKey`, `songFileKey`: `stems/**` of a song with an audio id maps to `library/<audioId>/`) builds keys only from validated ids (no path can leave the
  song's or the audio's prefix). Shared stems are reachable only through a song row of the member's own church. `apps/web/src/api/data.ts` is the only SQL for church data; every function takes `orgId` first.
- Only the stems are shared between churches, through `songs.audio_id` (`aud_<24>`, minted by `songs:publish` or a
  migration, never derived from a title; files at `library/<audioId>/stems/`, manifest included: it holds audio facts only).
  Everything else is per church: song row, `analysis.json` and its history, `chart.pro`, arrangements, services, members.
  `pnpm songs:share "<title>" --from <slug> --to <slug> [--as "<title>"] [--apply] [--target prod]` (dry run first; `--all`) gives
  another church its own row with the same `audio_id` and copies only `analysis.json` and `chart.pro`. Deleting a song or a
  church (`songs:delete`, `churches delete`) keeps `library/<audioId>/` while another song row (archived too) uses it.
  `songs:publish` writes new audio under `library/`, and into the existing audio of a row that has one.

## Roles
- Per church, permission bundles in `apps/web/src/shared/permissions.ts` (`createAccessControl`), shared by the
  Worker (enforces) and the app (shows/hides): member (play, own arrangements), editor (+ chords,
  lyrics, sections, charts, song details, any arrangement), admin (+ add and archive songs, members and
  editors), owner (+ church settings, admins/owners). Code checks permissions (`can`), never role names.
- Platform super admin: `users.platform_admin`, outside churches. Only they run Music.AI (credits) and
  manage any church from the CLI. It does not bypass church membership in the Worker.
- Churches are added only by the CLI: `pnpm churches add <slug> <name> [--owner <email>]`; people by
  `pnpm members add <email> [name] --church <slug> --role <role>` (`pnpm members platform-admin`), Members, or
  a join link. No open sign-up and no church creation in the app; the Worker closes every organization endpoint except
  set-active, list, get-active-member(-role) and has-permission.
- Admins and owners also manage people in the app (`/api/church/members`, `apps/web/src/api/members.ts`): owners any
  role, admins only member and editor; nobody changes or removes themselves; removal ends the person's
  sessions in that church and deletes an account left in no church (not the platform admin).
- Join links (`join_links`, `apps/web/src/api/links.ts` `/api/church/links`, `apps/web/src/web/components/JoinLinks.tsx` in Members):
  one person (single use, 3 days) or shared (1 day), role up to admin (admins up to editor); only the secret's
  SHA-256 is stored, the address is shown once. `/join/<token>` (`apps/web/src/web/pages/JoinPage.tsx`, outside the app
  in main.tsx; `apps/web/src/api/join.ts`): GET shows church + role (404 unknown, 410 expired/used/off), POST start
  {email} adds a 30-minute `join_requests` row, then the normal emailed-code sign-in (`EmailCodeSignIn` in
  AuthGate), then POST finish (session) adds the member (`data.joinWithLink`, row locked; already a member =
  unchanged, link unused) and the page sets the active church. Better Auth `disableSignUp` is false, but its
  user create hook (auth-options.ts) refuses any address without a live join request, and auth.ts only
  emails codes to accounts or join requests. Ended links (expired, used up, off) are deleted 7 days later and
  expired join requests at once, whenever the church's links are listed (`data.deleteStaleJoinData`); a failed
  finish removes the account the code made if it is in no church (`removePersonIfChurchless`).

## Layout
- `apps/web/src/web/lib/bytestream.ts` (`ByteStream`, `download`): a file that arrives over time; consumers
  wait for bytes, downloads resume with Range and cancel via AbortSignal. `apps/web/src/web/lib/audio-cache.ts`
  (`openStem`, `audioCache`): complete fingerprinted files go to Cache Storage, registry in
  localStorage, LRU of unpinned songs (300 MB), pin = "Save offline", cleared on sign-out.
  `Mp3Indexer`/`Mp3Feed` in `decoders.ts` index MP3 frames as bytes arrive (length from the Xing tag).
- `apps/web/src/web/lib/engine.ts`: `StemEngine`. Chunked playback: decodes 8 s chunks around the
  playhead, keeps about 20 s ahead, and schedules `AudioBufferSourceNode`s at exact sample
  frames. One `GainNode` per stem. Solo rule: any solo means non-soloed stems are silent,
  and mute always wins. Recreates the AudioContext at the stems' native sample rate.
  Parts of a combined stem are downloaded on demand (`ensureLoaded`/`joinPlayback`).
  Streaming: playback starts after the first seconds of every heard stem; if a download falls
  within 1 s of the playhead it stalls ("Buffering…") and resumes at 6 s ahead. `unload()` aborts
  all downloads. `setBeats/setClick` schedule the click on the stems' clock.
- Tempo (`StemEngine.setTempo(rate)`, 0.7-1.3, `apps/web/src/web/lib/tempo.ts` steps/memory): plain playback only (timelines stay at 1).
  Sources play at `playbackRate = rate` (`position` = clock * rate, chunk and click times divided by rate) and the
  KeyBus shifter turns the pitch back: shift = key - 12*log2(rate), fractional semitones allowed (`MAX_SHIFT` 12).
  A change restarts the sources from the same position (brief gap), so the page applies it on each step.
- `apps/web/src/web/lib/key-shift.ts` (`KeyBus`): key change for the Practice player (±6 semitones, same tempo). Stems and
  click play into the bus; at the original key it is a straight wire, otherwise one Signalsmith Stretch
  AudioWorklet (npm `signalsmith-stretch`, lazy chunk) shifts the summed stems and the click is delayed by its
  latency. `StemEngine.setKey`. Key is stored per song as the chart's `transpose` (`chart-view.ts`), so Charts
  and Practice agree; `transposeAnalysis` moves the chords shown in Practice.
- `apps/web/src/web/lib/mix.ts`: pure mix rules (`computeMix`, `families`, `lazyFlags`), shared by the engine
  and the UI. A group can have a combined stem (`mix: true`, a file named like its folder) plus
  parts; they never play together. Parts are fetched after the first load (`preloadParts`, skipped
  under Save-Data). Display order is `sortStems` in `apps/web/src/web/lib/sources.ts`.
- `apps/web/src/web/lib/decoders.ts`: MP3 frame indexer (Xing/LAME gapless delay and padding) and WAV
  slicer, each decoding byte-range slices. Other formats fall back to a full decode.
- `apps/web/src/web/lib/sources.ts`: `StemSource` (zip, library manifest), `fetchLibrary` (the active church's
  songs, `?church=<id>` so the offline copy is per church). Manifests list `tiers` (standard VBR q4,
  saver VBR q6, original), per-stem fingerprints `v` (`file.mp3?v=<hash>`) and waveform `peaks`.
- `apps/web/src/web/lib/api.ts`: the typed API client (`hc<AppType>`, Hono RPC): `songsApi`, `membersApi`, and `call()`
  (typed ok body, else `ApiError` with the server's `{ error }`). Every JSON call goes through it, so an API
  change the app does not follow fails `pnpm build` (`tsconfig.app.json` references `tsconfig.worker.json`
  for the API's types). Song files (audio, manifests, `chart.pro`, `analysis.json`) stay plain URLs (`songFile`)
  for Range streaming and the offline cache. `apps/web/test/client.test.ts` runs the client against the real app.
- `apps/web/src/web/lib/church.tsx` / `church-context.ts`: the active church and the switcher. `apps/web/src/web/lib/address.ts`:
  the Practice address rules (`?song=<id>` alone chooses the song; no `?song` = nothing open; a service item with its own
  key links `&key=<semitones from the recording>`: `serviceKeyShift`/`keyFromAddress`, applied once and dropped from the address).
- Two layouts, mobile and desktop (`apps/web/src/web/lib/layout.ts`, rules and tests; `layout-provider.tsx` writes `data-layout` and
  `data-platform` on `<html>`; the `mobile:`, `desktop:`, `ios:`, `android:` variants are in index.css). Phones (under 768 px, or a
  touch screen under 500 px tall) are mobile only; other touch screens start mobile; a mouse screen starts desktop from 1024 px;
  the choice is remembered per device. Design rules for phones and tablets: `.kiro/steering/mobile.md`; rules for every screen (shared parts, `Hint`, header): `.kiro/steering/ui.md`. Mobile Practice: `TransportBar` picks `MobileTransport` (both times and a visible seek slider, click / back 5 s / play / forward 5 s / key button, the views as a floating pill with a settings button; tempo and key, click and settings open as `MobileSheet`s). The panel contents (`components/player/panels.tsx`: `ClickPanel`, `TempoKeyPanel`, `ViewPanel`) are the same ones the desktop popovers show; the quality select, offline button and Open zip move into the settings sheet on mobile. The sidebar is a drawer exactly when the layout is mobile (`useIsMobileLayout`); the account menu holds the "Mobile view" / "Desktop view" switch where one is offered.
- Live mode (`/live?service=<id>&n=<index>`, `apps/web/src/web/pages/LivePage.tsx`, outside the sidebar layout: a fixed full-screen view, no audio): the setlist's
  charts one song at a time for playing on stage (MacBook, iPad landscape, iPhone portrait). It reuses `ChartPages` with a `live` prop (the chart
  fills the room; its own view settings under `LIVE_VIEW_KEY` `worship-hub:live-view`, apart from Charts; A−/Fit/A+ and a 44 px View button; a pinch steps the
  text size; a swipe that begins on the last sheet goes to the next song, on the first to the previous; Prev/Next page buttons do the same). Under the chart a set
  strip: Prev, numbered chips (names on wide screens), Next. Each song shows in the key the service plays it in (`serviceKey`). Keeps the screen awake
  (Wake Lock) and shows an "Offline" pill. "Go live" links are on the Home upcoming-service card and the service page.
- Saving for offline, silent (`apps/web/src/web/lib/saved.ts`, `keep-ready.ts`): `withSaved(key, load)` keeps what a load returns in Cache Storage META
  (`audioCache.putJson/getJson/deleteJson`, made-up `/__saved/<key>` addresses, cleared on sign-out with the rest) and with no network (`isOffline`) gives the
  saved copy. `services-api.ts` reads (`listServices`, `getService`, `getNextService`) go through it; changes (`updateService`, `saveItems`) refresh the saved copy and
  `deleteService` forgets it; `fetchChartText` (`use-chart.ts`) does the same for `chart.pro`, and `fetchAnalysis` for `analysis.json`. `keep-ready.ts`:
  `songsOf(service)` (song lines with a chart, not archived), `keepServiceReady` (loads each song's chart and analysis, 3 at a time, stops quietly offline),
  `readyStatus`, `readyLabel` ("Ready offline ✓" / "N of M saved offline") and the `useKeepReady(service)` hook, used by LivePage, ServicePage and the Home card
  whenever a service is on screen online. `savedKey.services/nextService` carry the church id (a church switch never shows another church's copy); `isOffline` is
  `navigator.onLine === false` or a fetch-failure `TypeError`. `live-touch.ts` (`swipeSong`, `pinchStep`, `stepScale`, tested) holds ChartPages' live touch decisions. Offline is read-only; stems are not saved by this (Practice's "Save offline" does that).
- Songs always come from the Worker at `/songs` (same origin). Sign-in is always on, also in development.
- Pages (react-router): `/` Home, `/members` (admins and owners: add, re-role, remove people; `apps/web/src/api/members.ts`,
  `apps/web/src/web/lib/members-api.ts`), `/practice` (stays mounted/hidden on other routes so audio keeps
  playing; the sidebar links back with `?song=` of the open song), `/charts`, `/arrange`.
  `apps/web/src/web/lib/now-playing*.ts(x)` shares song/playing state and a transport from Practice.
- Practice player: `TransportBar`, drawn into the bottom dock (seek line on its top edge; song + facts;
  volume popover (master gain, `KeyBus.master`), back, stop (`StemEngine.stop`: to the start), play, forward,
  repeat (plays again from the start at the end; tinted with a dot when on), time and bar; click, a
  "143 bpm · E" button (Tempo & Key panel: − value + for each, Reset) and view-settings popovers, Edit;
  volume and repeat remembered per device, tempo and key per song; the key shows its move, "E +3" / "E (+3)"; the click
  is controlled only from its popover, no Click lane), views Stems (`StemTimeline` on wide screens, `StemRow` list on phones), Lyrics,
  Chords, Shapes (`apps/web/src/web/components/player/`). `Popover` (play-bar panels, on the shadcn popover).
- Charts: `apps/web/src/web/lib/chart.ts` parses ChordPro (`{cue: m:ss}` ties a section to the stems), `ChartPages`
  shows sheets, `ChartEditor` edits (editors and up; Worker PUT `chart.pro`). Chart-only songs are
  `songs` rows with `has_stems` false.
- Arrange (`apps/web/src/web/pages/ArrangePage.tsx`, own `StemEngine`): `apps/web/src/web/lib/arrangement.ts`,
  `StemEngine.setTimeline(...)`. Arrangements are rows in Neon. Plan: `docs/arrangements.md`.
- Analysis: `apps/web/src/cli/analyse.ts` (`pnpm songs:analyse <song> --church <slug>`, Music.AI REST, no SDK;
  platform admin only; key in Keychain `musicai-worship-hub`) -> `songs/<song>/analysis/raw/`;
  `apps/web/src/cli/lib/analysis.ts` -> `analysis.json`. `apps/web/src/web/lib/analysis.ts`, `apps/web/src/web/lib/chord-shapes.ts`.
  Editing in Practice (edit mode belongs to the page it was started on, Lyrics or Chords): while it is on, the whole top bar
  (title, sidebar button, song search, quality, offline, zip) and the view tabs are hidden, and `EditBar` (Save changes, Discard
  changes, Versions, Done; no text, only a failed save shows one) is `sticky top-2`. Versions is a modal
  (`VersionsDialog`, `apps/web/src/web/components/player/EditControls.tsx`; `ui/dialog.tsx`). Done, Esc, Back, another page or another
  song with unsaved changes opens "Save your changes?" (`UnsavedDialog`: Save / Don't save / Cancel); without changes
  they just end edit mode, and Esc closes an open box (chord, line, modal) first. Blocking navigation needs a data
  router: main.tsx uses `createBrowserRouter` and Practice calls `useBlocker`. Edits stay in a draft in the browser
  until Save changes (the Worker then replaces R2's analysis.json, not the database); closing the tab with a draft asks
  too (`beforeunload`). `apps/web/src/web/lib/analysis-edit.ts`: a changed word keeps the time of the word it
  replaces; `addLines` adds lyric lines snapped to a beat with the words spread by length; Tap to sync is in
  `components/player/LyricTools.tsx`); the Worker keeps each replaced version in `analysis/history/`.
  Words Music.AI was unsure of (score < 0.4, `apps/web/src/shared/doubt.ts`) keep that score in percent as a 4th number
  of the stored word `[w, t, end, doubt]` (`Word.doubt`); retyping or approving a line drops it. In Practice's
  Lyrics edit mode a panel beside the text box ("Check words (N)" sheet on mobile) lists those lines with Listen and Approve
  (`DoubtPanel` in `LyricsEditor.tsx`; Approve waits while text is not applied). `pnpm songs:doubts "<song>" --church <slug> [--target prod]` adds the
  scores from the raw results to an analysis that is already online (history copy first; retyped/moved words
  are left alone; safe to repeat).
- Lyrics edit mode is a text box in ChordPro (`components/player/LyricsEditor.tsx`), prefilled from the Lyrics view with no timing or cues:
  `{comment: Heading}` rows, chord-only rows (`[C] [F]`), sung rows with brackets before the letter a chord sits over. You edit words, line
  breaks, headings and bracket places; Apply (or Save changes, which applies first) turns the text back into timed lines
  (`apps/web/src/web/lib/lyrics-text.ts` `lyricsToText` / `applyLyricsText`: `matchWords` keeps the time of unchanged words, new words get a time
  between their neighbours, doubts stay only on unchanged words). Chords are managed by the Chords view only: the n-th bracket must be the
  n-th chord change as the view shows it (same name, `lyricChanges`), else the text is refused with the line and the reason; chords,
  `analysis.sections` and beats are never changed. Sections are treated like chords: each Chords-view section must have its heading (its
  name), in time order, else the text is refused; such a heading only sets where the section shows (its name and time stay the Chords
  view's), and headings with other names are the Lyrics view's own. The result is stored in `analysis.json` as
  `layout` (`LayoutRow[]`: `["h", label, section start ms | false (own heading)]`, `["c", [chord start ms...]]`, `["l", line index, [[chord start ms, word, letter]...]]`; chords are
  tied by start time, never by name). `apps/web/src/web/lib/lyric-layout.ts` `resolveRows` reads it (the Lyrics view and the text box both use it):
  a chord added or retimed in the Chords view finds its place by timing, a removed chord disappears (sections the same: a heading follows
  its section's rename, goes with it, and a new or moved section gets its heading by timing), and the first heading is moved above a
  pickup chord (a heading's loop is the section holding its time, `sectionIndexAt`). Without `layout` the view is built from timing
  (`buildRows`, `Line.places`, `barsPerLine`, all read only: the first Apply replaces them). Edit bar: Tap only (disabled while text is
  unapplied), plus Copy lyrics between sections; Add line, All lyrics, Bars, Move chords and the per-line editor are gone. Build from analysis
  uses the layout when there is one (headings with cues, chords where the layout puts them; quick chords and max words are ignored).
- Key changes (Nashville numbers after a modulation): `analysis.keys` (`[[chord start ms, key]...]`, `KeyMarker` in `apps/web/src/web/lib/analysis.ts`,
  optional, time order) says a new key starts at that chord; the chord and those after it count from that key until the next marker (`keyAt`,
  `numberAnalysis`), earlier chords from the song key. A minor key counts from its relative major, the same rule as the song key. `transposeAnalysis`
  moves the song key and every marker together. A number typed in a chord box becomes a chord in the key in force there (`chordTyped`). Set in
  edit mode in the Chords view's chord box ("Key starts here" list, "This chord is 1" = the chord's root; `setKeyAt`, `setKeyToChord` in
  `analysis-edit.ts`); removing the chord removes its marker. `KeyTag` ("Key A") marks it in the Chords and Lyrics views.
  In the Lyrics edit text box a marker is a `{key: A}` line above the row or sung line whose first chord it starts at, or `{key: A}`
  right before a bracket inside a row (`lyricsToText(rows, a)`); `applyLyricsText` ties each such line to the next bracket's chord and
  sets, moves or removes `analysis.keys` to match (chords, sections, beats unchanged). Brackets after it count from that key in
  numbers mode (its `namesFor` re-reads the names with the new markers). A `{key}` for the key already in force adds no marker (one
  already stored there stays, so an unchanged Apply changes nothing); a bad key name, a `{key}` with no chord after it, or two on one
  chord is refused with its line.
  Charts have the same thing in ChordPro (`chart.ts`): the first `{key: G}` (before any chord, or while the chart has no key) is the chart's key; a later
  `{key: A}` on its own line is a key change that starts at the next chord (`ChartSegment.change`; every chord from it on carries `key`, the key it
  counts from; the same key again or an unreadable one is ignored). `chordDisplay` (`chart-view.ts`) gives `show(chord, key)`, which shows every chord by the Numbers/Letters setting whichever way it was typed (a
  number in the text is read as a chord in the key it counts from, so letters mode and transposing handle it; a `5-G` range is shown part by part; text that
  is neither stays as typed), and counts numbers from
  that key (the new tonic is `1`), and `tag(key)`, the new key as it sounds now: changing the chart's key moves the letters and the tags, never the
  numbers. `ChartFragment`/`ChartView` draw the `KeyTag` (`tone="sheet"` on a sheet) in front of the chord. `ChartEditor` has a "Key change" list
  (inserts `{key: X}` at the cursor, like Mark cue). Build from analysis (`chart-from-analysis.ts`) writes a `{key}` line in front of each marked chord
  (it splits a line there, never drops or merges the marked chord, and spells later chords for the new key; `chordChanges` keeps a repeated chord apart
  when a key starts at it). Stems and Shapes views ignore key changes.
- `apps/web/src/web/components/AuthGate.tsx`, `apps/web/src/web/lib/auth-client.ts`: login form (email, then 6-digit code),
  sign-out. `AuthScreen` is the card the screens before the app share (sign-in, choosing a church).
- Local dev: `pnpm dev:api` (the Worker on 127.0.0.1:8787, local R2 in the main checkout's `.wrangler/state`,
  shared by worktrees) + `pnpm dev` (Vite with hot reload, forwarding `/api` and `/songs`; `vite.config.ts`).
  `pnpm songs:publish` without `--target prod` writes the dev database and that local R2 (dev ids; its upload
  record is kept apart in `.publish-state.json`). `pnpm db:local` (`docker-compose.local.yml`) is an optional
  Postgres on this machine: `apps/web/src/shared/local-neon.ts` sends the Neon driver through a WebSocket proxy when a
  database URL is localhost (both URLs local or both hosted).
- `apps/web/src/cli/lib/song-files.ts`: reads a local folder of songs (`./songs` or `SONGS_DIR`): stems, groups,
  manifests, qualities and their re-encoding. Used by `songs:publish`, `songs:analyse` and `songs:pack`.
- `apps/web/src/api/` (Hono, Zod via `@hono/zod-validator`): `app.ts` (`createApp(provide)`: `/api/auth/*` to Better
  Auth behind an allowlist, `/api/church/members` to `members.ts`, `/songs/*` to `songs.ts`; exports
  `AppType` for the typed client), `index.ts` (Worker entry: a pool and Better Auth per request),
  `tenant.ts` (`church`, `sameOrigin`, `need(permission)`, `songOwned` middleware), `validate.ts`,
  `songs.ts` (song, chart, analysis, arrangement routes), `files.ts` (R2 serving with Range/HEAD/304
  and edge cache), `data.ts`, `keys.ts`, `auth.ts` (Better Auth per isolate, a Neon pool per request),
  `auth-options.ts` (shared with the CLI), `mail.ts` (Resend). Tests drive the real app with
  `app.request()` over PGlite and a fake bucket (`apps/web/test/app.ts`).
  Regenerate types with `pnpm cf-typegen`.
- `apps/web/src/cli/`: `publish-songs.ts` (`pnpm songs:publish --church <slug> --target prod`), `churches.ts`,
  `members.ts`, `analyse.ts`, `pack-song.ts`, `db-migrate.ts` (`pnpm db:migrate`), `share-song.ts` (`pnpm songs:share`).
  Scripts default to the dev database; `--target prod` uses `.prod.vars`. Scripts use the owner login
  (`DATABASE_OWNER_URL`); `pnpm db:app-role` manages the app's role.
- `songs/` is gitignored. Song folders or symlinks go there for local testing.

## Auth model
- Invite only, no passwords. People are `users` rows linked to churches by `members` rows.
- The sign-in endpoint answers the same for members and strangers and only emails people with an account
  or a live join request (a join link opened in the last 30 minutes).
- Sessions last 30 days with a 5-minute signed cookie cache, but song routes read the `members` row
  (memoised 30 s), so removing a member or changing a role applies within 30 s.
- After sign-in the person lands in their earliest church (`session.activeOrganizationId`).
- Secrets (`DATABASE_URL`, `BETTER_AUTH_SECRET`, `RESEND_API_KEY`) live in Worker secrets; locally
  `.dev.vars` (development branch) and `.prod.vars` (production), both gitignored. Two database logins:
  `DATABASE_URL` is the app role `worship_hub_worker` (data only, no DDL; the Worker, locally and deployed) and
  `DATABASE_OWNER_URL` the owner (scripts and migrations only). Never put
  them in `VITE_*`.

## Verified
- Desktop Chrome, 12-stem 6:25 MP3 song: JS heap about 120 MB while playing (about 1.95 GB with a full
  decode); load about 3.8 s, time to sound about 150 ms, seek about 40 ms; chunked decode bit-exact.
- Production is live: sign-in by emailed code, songs, analysis editing, tenant isolation (another
  church's song id returns 404; covered by `apps/web/test/worker.test.ts`).

## Not yet verified
- Android devices; iPhone Safari only partly (zoom fix done).
- WAV stems with real files; m4a/ogg/flac full-decode fallback.
- A second real church end to end (switcher with real people).

## Decisions
- PWA over native: Web Audio gives sample-accurate multi-track sync on both platforms.
- Cloudflare over AWS/Vercel: R2 has no egress fees (stems are about 140 MB per song and are
  reloaded often). Budget is up to $5/month. Wrangler is the IaC, not Pulumi/SST.
- Neon over Supabase: Supabase free projects pause after about a week idle.
- Stems are copyrighted: the Worker only serves them to signed-in members of the song's church.
- Prefer MP3/AAC at 256-320 kbps for the team, since phone data and load time matter.
- Large R2 copies run inside Cloudflare (a temporary Worker bound to both buckets), never through a
  laptop.
- Deploys should run `pnpm db:migrate --target prod` before `pnpm cf:deploy` (GitHub Actions, planned).

## Service assignments
- Assignments: service lines of kind `assignment` (title + `people` jsonb `[{userId|null, name}]`, max 8): who plays or serves where.
  They are not part of the order: the service page shows them in their own Assignments tab (`?tab=assignments`), and the
  Home card lists them under the setlist. Moving one only passes other assignments.
  Suggestions are the code constant `apps/web/src/shared/assignments.ts` (no table); any free-text title works. A member is saved by
  `userId` and shown by their current name; someone who left the church shows as plain text. `GET /api/church/services/people`
  (planners, names only) feeds the picker. `ChoicePicker` (popover, bottom sheet on mobile) and `AssignmentPeople` are the shared parts.
- `PATCH /api/church/members/:id` takes `{role?, name?}`; the name is `users.name`, so it is the same in every church.

## Possible next steps
- See the GitHub issues (P1 first).
- Backups of edited data (analysis, charts, arrangements) beyond R2 history.
- Admin pages: members, songs (presigned-PUT upload, peaks at upload), Music.AI from the app.
- Lineups, recurring assignments, availability; A-B loop, playback speed, key/tempo change.

## Repo
- Code is public; all rights reserved (see `LICENSE`). Before every commit and push, follow
  `.kiro/steering/public-repo.md` (no secrets, personal data, lyrics, audio, third-party material or
  tenant names). Personal notes for this machine go in `.kiro/steering/local.md` (gitignored).
- Work is tracked in GitHub issues: labels `P1` (next), `P2` (soon), `P3` (later) plus `area:*`
  (infra, security, ops, admin, player, product, legal) and `dependencies`. Add an issue for every
  concern worth tracking.
