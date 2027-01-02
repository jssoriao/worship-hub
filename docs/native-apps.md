# Native apps: what iOS and Android do the same way

The iPhone/iPad app (`apps/ios`, SwiftUI) came first; the Android app (`apps/android`, Kotlin and Jetpack Compose) follows
it. This file holds the decisions both apps share, so they behave the same. Each app looks native to its platform (iOS:
system bars and Liquid Glass; Android: Material 3, see "Platform look"), but the screens, words, rules and behaviour are
the ones below. When a decision changes, change it here in the same pull request.

v1 is for the worship team: practise with the stems, read charts, see services, and use all of it offline. Editing
(chords, sections, lyrics, charts, members) stays on the web; the apps edit only songs On This Device (charts, the
song's own info, and its beat and chords files), and church songs are read-only in them. The exception is planning
services (editors and up), see "Planning services".

## Building against the API

- The API is the web app's Worker (`apps/web/src/api`), the same for every client. Its description is
  `contracts/openapi.json` (`pnpm contract` in `apps/web`); each app generates its client from it at build time and never
  hand-writes request or answer types. See `contracts/README.md`.
- Every route is under `/api`. Song files are plain URLs, `GET /api/songs/<songId>/<path>` (`stems/manifest.json`, stems,
  `chart.pro`, `analysis.json`), with Range and ETag support; a stem URL carries `?v=<fingerprint>` from the manifest, so
  a saved copy of that URL can never be out of date.
- Rules shared with the web (chords, keys, Nashville numbers, ChordPro charts, the analysis sheet) are checked against
  `contracts/golden/chords.json` (`pnpm golden` in `apps/web` writes it from the web's code). Each app's tests read that
  file and must answer the same for every case. Port the web's rules (`apps/web/src/web/lib/chords.ts`, `chart.ts`,
  `chart-view.ts`, `analysis.ts`, `lyric-rows.ts`, `lyric-layout.ts`, `mix.ts`); the iOS ports are in
  `apps/ios/Packages/WorshipHubKit/Sources` (`WorshipHubMusic`, `WorshipHubAudio/Mix.swift`), the Android ones in
  `apps/android/music`.
- Supported systems: iOS and iPadOS 26 and up; Android 10 (API 29) and up.
- The release build talks to `https://worshiphub.jssoriao.dev`. A debug build can be pointed at the local Worker and
  start signed in (see "Testing").

## Sign-in and session

- Invite only, no passwords. The person types their email, the app asks for a code with
  `POST /api/auth/app/request-code` (no captcha: the Worker limits it per address and per IP), then signs in with
  `POST /api/auth/sign-in/email-otp`. The answer's `set-auth-token` header is the session token: keep it in the
  platform's secure store (Keychain; on Android encrypted with a key in the Android Keystore, in app storage that is not
  backed up) and send `Authorization: Bearer <token>`.
- After sign-in: the person's churches (`GET /api/auth/organization/list`); if the session has no active church, a church
  picker. Switching church (`POST /api/auth/organization/set-active`) answers with a renewed token in `set-auth-token`:
  keep it. A church switch closes the open song.
- Only a definite answer that the session ended signs out: a 401 in the API's own JSON, or `get-session` answering `null`.
  Then forget the token and show On This Device (sign-in is in the account menu). A timeout, no network, a DNS or TLS
  failure, a 5xx, a 429, any other 4xx, an empty or unreadable body, or a 401 that is not JSON (a captive portal's or a
  proxy's page) never signs out: it is "offline" (see "Offline rules"). 409 `no-active-church`: show the church picker.
  429: "Too many tries".
- Sign Out asks first ("Sign out? Saved church songs are removed from this device."; offline it adds that signing in again needs the internet). It then ends here at once, also offline, and removes everything saved for the person: saved answers, stems, per-song
  settings, the church waiting to be told to the server. The server is told in the background (best effort, 10 s, with
  the old token sent explicitly); offline, the server's session lives until it expires.
- A fresh install starts signed out, even if the platform kept the secure store from an earlier install.

## Screens

- Two tabs: **Songs** and **Services** (bottom navigation; a sidebar on tablets where the platform does that).
- **Songs**: the open library's songs (title, then artist and key; a mark on the one open in the player), with search
  and pull to refresh. The title bar is the library's name (On This Device, or the church). Its account menu (the person icon):
  signed in, the email and a Library section (On This Device, then each church, a check on the open one), Storage, Appearance,
  Sign Out; signed out, "Sign In to a Church", Storage, Appearance. A signed-in person with no active church sees the church
  picker, which also has On This Device.
- **Song page** (from Songs or a service): the song's chart (see "Charts") with a key bar at the bottom, and Play. A song
  opened from a service starts in that service's key (`Chords.serviceShift(songKey:serviceKey:)` on iOS) unless a key is
  already saved for the song.
- **Services**: "Coming Up" and "Earlier", each service with its name (title, or the day) and "Sun, Jan 3, 2027 ·
  9:30 AM · 3 songs". A service: its order (headers, songs with the key they are played in and their notes and links,
  other items) and its assignments apart. A song line opens the song page. Editors and up also get Add Service and Edit
  (see "Planning services"); members see neither.
- **Docked player**: while a song is open, a bar docked above the tab bar on every screen: the song's name, its key and
  tempo (or "Downloading stems 3 of 12"), back 5 s and play/pause. A tap opens the full player. The song open when the app
  closed comes back to the dock (not playing) the next time it starts.
- **Full player** (a sheet over any screen): close (chevron down), the song's name, and in the toolbar:
  - **Chart**: closes the player and opens the song's page, so its chart is one tap away from anywhere. The player has
    no chart of its own.
  - **More**: Back to the Original Key and Tempo, Reset the Mix, Refresh Song, Close the Song.

  Under it: a position slider with the time played and left, back 5 s / play-pause / forward 5 s, and the stems (each with
  mute, solo and volume; the parts of a combined stem set in under it), key and tempo steppers, and the click.
- Words are short; no explaining paragraphs on screens. Touch targets at least 44 pt (iOS) / 48 dp (Android). Nothing
  needs a long press or a gesture without a visible button as well.

## Planning services (editors and up)
Editors, admins and owners add a service, change its details, change its order and change who serves, in both apps. Members
only read. The server decides on every write; what the app shows or hides is cosmetic.
- **Who may**: the app asks the server, `POST /api/auth/organization/has-permission` with `{"permissions":{"service":["plan"]}}`
  (answer `{success}`), so no role name or permission table is copied into an app. The answer is kept per church (saved key
  `<church>/permission.service.plan`) and asked again whenever the church's services load online. Unknown is no: no edit
  controls. A write the server answers 403 turns the controls off at once ("You can't plan services here.").
- **What can be done**: add a service (date, optional time, title, notes) and open it; edit those details; edit the order
  (songs, items, headers: add, reorder, remove, a song's key and notes, an item's name and notes) and the assignments (a
  place from the suggestions or any name, up to 8 people each, a member of the church or a typed name). **Not included**:
  deleting a service, copying a service, adding a song to the church (songs stay read-only here; the picker lists the
  church's songs, archived ones are not offered), editing a song line's links (links are kept as they are).
- **Words and limits** are the web's: date a real `YYYY-MM-DD`, time `HH:MM` or none (a time can be removed), title up to 120
  letters, notes up to 1000, a line's notes up to 4000, a key up to 12 letters (empty is the song's own), 100 lines, 8 people
  per assignment. The suggestions are `DEFAULT_ASSIGNMENTS` of `apps/web/src/shared/assignments.ts` (keep both lists the same);
  a suggestion already used by an assignment is hidden (same name: trimmed, spaces collapsed, case ignored). The server's own
  messages are shown as they are (for example "There is already a service at that date and time").
- **Draft and save**: each editor works on a draft and sends it with Save (the details with a change of only the fields that
  differ, the order and assignments as one whole list, because the server replaces the whole setlist). The draft starts from
  every line of the service and keeps what the person did not touch (line ids, keys, notes, links, people by user id).
  Cancel, Esc or a swipe down with changes asks "Save your changes?" (Save / Don't Save / Cancel). Reordering works only inside
  the order or inside the assignments. Each move, add and remove has a visible button; a swipe is extra.
- **People** come from `GET /api/church/services/people` (names only, loaded when the editor opens, online only); a typed
  name works without it. Copies saved before the apps knew user ids have no ids for the people: such a service can't be edited
  until it has been loaded again from the server.
- **Offline**: every edit control is disabled and the screen says "You're offline." next to it (the same word as Refresh Song).
  Nothing is queued; a write that can't reach the server says the same and keeps the draft.
- **Saved copies**: the answer of a write (the server's service) is saved as `<church>/service/<id>`, the services list and the
  next service are loaded again and saved (`<church>/services`, `<church>/next`), all under the church captured BEFORE the
  request and only while that church is still the one on screen. A switch mid-request saves nothing under the other church
  and asks the server nothing more.
- **The web API**: `createService`, `updateService`, `saveServiceItems`, `listServicePeople`, `hasPermission`. The generated
  body cannot say `"time": null`, so removing a time is sent by hand (PATCH with `time: null`, same gate and token). No
  delete or copy call exists in either app.
- **Android** follows the same rules with the same words. Kit: `ServiceEdit.kt` (`ServiceEditRules`, the twin of iOS
  `ServiceEditRules`, and `ServiceWrite`), `WorshipHub.canPlanServices/createService/updateService/saveServiceItems/servicePeople`
  (hand-built requests, so `time: null` is sendable). App: `AppModel.canPlanServices` (saved per church, unknown is no) and
  `writeService`, which runs on the app's own scope so a write finishes and is saved even when its sheet is gone, and saves
  only while the captured church is still the current one. Screens: Add in the Services top bar, Edit (Details, Order and
  Who Serves) on a service, `screens/ServiceEdit.kt` (modal bottom sheets, dialogs at screen level, the draft kept over a
  rotation, "Save your changes?" from Cancel, Back or a swipe down, 48 dp targets, visible Move Up and Move Down). Edit is
  disabled offline with "You're offline." and the lines editor waits for a fresh online load of the service.
  An editor already open stays open offline with Save greyed and the same note (Save your changes? offers Don't Save or Cancel).
  A write runs in the church switches' queue: a switch asked for first runs first and the write is then not sent ("The church
  changed before this was saved."); a switch asked for during it waits. Links on a service line are kept as the text the server
  sent, so saving the order never drops one.

## Practice player

- All stems start on the same sample and stay in step after seeks, key and tempo changes, and when a part arrives late
  (iOS measured 0.0 ms apart on a device). Start every player prepared, then all at one host time a little ahead.
- One clock for all stems: every stem is decoded and mixed into one output (iOS: player nodes on one engine; Android: one
  mixer and one AudioTrack), never one independent player per stem, since separate players drift apart over minutes.
  Mute and solo only change a stem's volume: never pause, stop or seek one stem on its own. A stem is positioned on its
  own only when its file arrives late, at the song's position.
- Seeking is exact in VBR MP3s (the stems' standard and saver qualities): decode from the exact frame through a frame
  index (as the web's `Mp3Indexer`), not the system's estimated MP3 seek, which lands a different amount off per stem.
- Mix rules are the web's `mix.ts`: any solo silences the stems that are not soloed, mute always wins, and a group's
  combined stem plays until the mix needs one of its parts (then the parts play instead; never both).
- Key: ±6 semitones (pitch shift, same tempo). Tempo: 0.7 to 1.3 with the pitch kept; a step is one BPM when the song's
  tempo is known, else 5 %. Both are remembered per song on the device; the key is shared with the song's chart, so the
  chart and the player always agree.
- Click: on the song's beats (from the manifest), off by default.
- The end of the song is where the longest stem ends (not where the first one does): playback stops, the position goes
  back to 0:00 and the button shows Play, as on the web. The playhead tick checks for it as well, so a missed end signal
  cannot leave the player "playing" at the end.
- Lock screen and headset controls (play, pause, skip ±5 s, seek). Pause on a call or when headphones are unplugged.
- Only the parts that follow the playhead redraw while playing (the position slider and times, the sung line of a
  chart); a screen that rebuilds its content on every playhead tick stutters.

## Charts

- **Which file**: the song's `analysis.json` when an editor marked it finished (`chartReady: true`, "Use as chart" in
  the web's Practice edit bar), else its `chart.pro`, else whatever the analysis has, else "No Chart Yet".
- **From the analysis**: the rows the web's Lyrics view shows (`resolveRows` in `lyric-layout.ts`: headings, rows of
  chords, sung lines with chords over the letters they sit on, key changes), at the "simple" chord level. Its sections
  are the Chords-view sections, with their times.
- **From `chart.pro`**: ChordPro sections and lines; a section's time is its `{cue}`.
- Letters or Numbers (Nashville, counted from the key in force: key changes restart the count), in the key the song is
  played in. Key bar at the bottom of the song page (− key +), the same key as the player.
- Text size: View menu (Larger, Smaller, Normal Size) or pinch, 0.6 to 2.5, remembered on the device.
- **Scroll or Pages** (View menu), remembered on the device: Pages by default on tablets, Scroll on phones. Pages:
  columns as tall as the screen, two columns on a wide screen (wider than 900 pt), side by side; swipe or use the page
  buttons (‹ 2 / 5 ›). The page number changes when a swipe ends, not halfway.
- **While the song plays** (it is open in the player): the section being played has a bar down its side, the sung line a
  soft background, and its words light up as they are sung. These always show, also with Follow off, so you can scroll
  away and see where the song is when you come back.
- **Follow** (on unless turned off, one on/off button in the toolbar, remembered on the device): each section's top goes
  to the top of the screen when it starts; when a section is taller than the screen, the sung line comes up near the top
  before it would be hidden. On Pages it turns to the section's page, and to the next page when the sung line is there.
  ChordPro charts have no timed lines: they follow by section.
- Tapping a section heading, a sung line or a row of chords plays from there (while the song is open).
- **Sections at the side**: a slim strip down the trailing edge with short names ("V1", "PC", "C"). A touch opens the
  full list (each with its first words, since a song has several sections of the same name, rows at least 44 pt; the strip
  grows into the list and shrinks back as one panel, a fade with Reduce Motion; it closes with its × button, a tap
  anywhere outside it, or the accessibility escape gesture); a drag
  along the strip jumps as it goes. While the song plays with Follow on, choosing a section moves the song there (and the
  chart follows); otherwise it moves the chart.
- View menu also has Refresh Song (see "Offline").

## Offline

- **Small answers** (the song list, services, a service, the next service, `chart.pro`, `analysis.json`, stem manifests):
  shown from the saved copy at once, then asked for again; song files are asked with `If-None-Match` and the saved ETag,
  so an unchanged file answers 304 and nothing downloads. Saved per church (a church switch never shows another
  church's copies), in storage the system does not clear. No network: the saved copy and, where nothing is saved,
  "You're offline." (never a raw error).
- **When things are checked**: on launch, when the app comes back to the foreground (at most every 30 s), when a screen
  opens, and on pull to refresh. No push notifications.
- **Refresh Song** (player's More menu, the song page's View menu): asks the server again for that one song's chart,
  analysis and manifest, says "Updated" / "Up to date" / "You're offline." in a short note, redraws the chart, and
  reopens the open song at the same place (paused) if its stems changed.
- **Stems**: in the app's cache folder (the system may clear it), one folder per song and quality, a file per stem and
  fingerprint. The stems the first play needs (combined stems) download first, three at a time; the parts after, at low
  network priority, except a part the mix needs right now.
- **Quality**: Auto (default: Data Saver on mobile data, Standard on Wi-Fi, a quality already on the device first),
  Standard, Data Saver, Original.
- **Mobile data**: before stems download on mobile data (or a hotspot, or Low Data Mode), the player asks "Download on
  Mobile Data?" with the size: Download, Always Download (turns on the setting), Not Now ("Waiting for Wi-Fi.").
  Setting: "Stems on Mobile Data".
- **Tidying** (on launch): songs not played for 5 days go, then the least recently played while over 5 GB. The next
  service's songs and the open song stay.
- **A stem is on the phone once**: a song two churches share is two songs (two song ids, each church's own chart and
  analysis, saved apart) with the same audio. A stem with the same quality, name and fingerprint is never downloaded
  twice: it is a hard link to the file the other song already has, each song keeps its own folder (removing one song
  never takes the file from the other), and "used" and the 5 GB limit count it once. On launch a pass joins copies that were
  saved before (same name, same size, same bytes). Tidying looks at the total again after each song it removes.
- **The next service**: its songs' charts, analyses and manifests are saved ahead (small); their stems download only when
  a song is opened. Nobody is asked to download a service.
- **Storage** (account menu, low key): three titled sections, each title larger and brighter than its rows with an icon, the size of
  its songs on the title's right (rows under a title are songs only). On This Device first (its songs A to Z, or "Nothing saved"),
  then, when signed in or something is saved, Church Downloads: "Church downloads" (used of the 5 GB limit, church downloads only;
  a stem two songs share counts once), Quality, Stems on Mobile Data; then Church Songs, A to Z: each song of any of the person's churches by its real title
  ("Removed song" only for a song in none of their saved lists), with its size, what it has (stems and qualities, chart, lyrics),
  when it was downloaded and last played. Each row has a ⋯ menu (and a swipe) to remove one; Remove All (church downloads only).

## Offline rules (iOS; Android follows)
Replaced rule: a church switch used to need the network. Now a church whose song list is saved on the device opens offline.
- **Never stuck on sign-in.** A stored session with no answer from the server opens the last library from its saved copy:
  the church on screen last time when its song list is saved, else On This Device with the session kept. Only a definite
  "session ended" (see "Sign-in and session") signs out.
- **Offline means** any failure that is not that answer and not a real refusal: no network, timeout, DNS, TLS, 5xx, a page
  that is not the API's, a body that can't be read (iOS `Error.isUnreachable`). Saved songs, charts, analysis, manifests,
  downloaded stems, services, service pages and Storage keep working. Raw errors are never shown.
- **The offline note**: a small pill under the title on Songs and Services, "Offline · showing saved copy"; once the saved
  song list is over a day old it adds "from <date, time>". A church opened offline and not yet told to the server keeps the same pill (no second line; the choice is kept across launches,
  observed state), never for a wish that only puts the server back where the screen is. While a switch waits for the network the pill
  reads "Switching to <church>…" with a spinner; `set-active` and the session check give up after 8 s (`WorshipHub.networkWait`), so
  a network that accepts and never answers opens the saved copy after about 8 s, not a minute. Not red, not a button; it goes with the next
  church request that works. A saved copy, even an empty list (no services), shows as the saved copy, not as an error. Saved data is
  shown as is (never hidden or blocked for its age).
- **The account's churches and the account** are saved at every confirmation, so the church menu works offline.
- **Switching church offline**: allowed when that church's song list (`<churchId>/songs`) is saved. The switch runs as online
  (one at a time, latest choice wins, "Stop playing?", the open song closes, the list clears) and shows that church's saved
  songs, services, analysis and manifests. The account on screen takes the church; the server's active church can't change
  yet, so the church is kept as the one to tell the server (iOS `pendingChurch`, account level, wiped by sign-out). A church
  with nothing saved: no switch, "Nothing saved for <church> yet. Connect once to open it." (offline, its menu row says
  "Nothing saved"). On This Device and back work offline as before.
- **Telling the server, before anything else.** While a church waits, no church request (songs, services, a service, the
  next service, charts, analysis, manifests, stems) is sent before `set-active` for that church succeeds: one gate in the
  client for every church operation and every song file (iOS `ChurchGateMiddleware` and `ensureChurch`), account calls
  (session, church list, set-active, sign-in, sign-out) pass. Concurrent requests share one `set-active`; a choice made
  meanwhile is told next (the waiting church is always the latest choice). If it can't be sent, the request is not sent
  either and counts as offline. The renewed `set-auth-token` replaces the stored token before the held request goes out
  (checked against the local Worker: the old token also stays valid for the same session).
- **Back online** (the network path returns, the app comes to the foreground, pull to refresh, Try Again): tell the server the
  waiting church, then check the session and church list and save them, then reload the screen. The server's own active
  church never overwrites a church still waiting.
- **Removed meanwhile** (`set-active` answers 400/403/404 in the API's JSON): that church's saved answers and the stems of
  its songs that no other church's saved list has are deleted, it leaves the church list, and "You're no longer in
  <church>. Its saved songs were removed from this device." shows; then the server's active church, or the church picker
  (which offers On This Device). Nothing is read or written under that church after this. The same cleanup runs for a church the
  fresh church list no longer has (removed while another church was open). The church named is the one whose activation was
  refused, even if the wish moved on meanwhile.
- **Background saving of the next service** (charts, analyses, manifests) is tied to the library it started in: every library change cancels it, it checks the library before each request and before any write or removal, so a switch never deletes the previous church's saved files.
- **Offline church access expires**: church libraries open offline only while the server confirmed the session (a working
  `get-session`) less than 14 days ago (`offlineChurchLimit`, iOS `SessionLease`) and the session's own end, as last
  reported, has not passed. A clock set back by up to a day is tolerated; an earlier one counts as expired. Each confirmation starts the 14 days
  again. On lapse the app signs out of churches here, as Sign Out does (token and every saved church answer and stem gone;
  device songs untouched), and opens On This Device with "Signed Out of Churches": signing in again needs the network. A
  session never confirmed on the device has nothing saved to lapse: On This Device, session kept. When the church has nothing
  saved and the network is down, On This Device is shown for now but not remembered as the person's choice: the church opens
  again when the network returns.
- **Server actions offline are disabled, not queued**: Refresh Song is disabled while the note shows. Sign Out always works
  (see "Sign-in and session"). The only thing kept for later is the church choice (it is state); the app sends no other writes.

## Where songs come from (planned)

Decided in Dec 2026, not built yet. One app, never a "standalone" and a "church" version: what decides a screen is where
a song lives and what the song has, not the app's mode.

- **A song has the same shape everywhere**: its stems (with a manifest), and optionally `analysis.json`, `chart.pro`
  and beats. The screens unlock by what is there: beats give the click and bars, an analysis gives the analysis sheet
  with line and word highlights, cues give section follow; a song with only a chart and stems still plays, with Scroll or
  Pages to move through the chart by hand.
- **Libraries** (one is open at a time, they are never mixed into one list):
  - **On this device**: no account needed, outside every church. The app opens on it when nobody is signed in; signed in,
    the account menu has "On This Device" next to the church.
  - **A church** the person belongs to.
  - **My Songs** (a personal account, which is a church with one member on the server, see `docs/plan.md`) is not
    built yet.

  Songs belong to their library: a device song is not moved into a church, and joining or leaving a church moves no
  songs (whether a device song can be copied into My Songs is open; the API has no route for it).
  A device song never touches the network, and what only a church has (Services, Refresh Song, church actions) is not
  shown for it, as what only a device has (rename, import, remove, beat file) is not shown for a church song. Opening a
  library closes the song open from the other one.

### On this device (no account)

- **Import** multitrack stems the person already has: a folder or a zip, or files picked from Files (iOS) / the system
  file picker (Android), or shared to the app. WAV, MP3, M4A/AAC and FLAC on both; AIFF and CAF on iOS only (Android
  has no decoder for them). A folder's subfolders are groups, as in a published song. One song per import; the
  stems take their names from the files and are put in band order. Copied into the app's own storage (iOS Application
  Support, Android app files), never its cache: these are the person's songs, so tidying (5 days, 5 GB) never removes
  them; Storage shows them apart and removes one only when asked.
- **Android import checks**: a zip is copied to a temporary file in the app's cache and read from its central directory
  by the app's own reader (a name with `..`, an absolute name, a drive letter, control or format characters, a part over 255 bytes, or a symlink is skipped and counted, never read; `__MACOSX`, dot files and non-audio entries are skipped too, all reported as "N files weren't imported"; the first folder level groups the stems). At most 64
  stems, 2 GB per file, 8 GB per song (the zip's copy and its inflated bytes share that budget), a 4 GB zip (checked while it is copied) and 5000 zip entries; the phone must keep 1 GB free; a file must start like its extension says (WAV, MP3 frame or ID3, AAC
  ADTS, M4A, FLAC). A song is written to a staging folder and moved into place when complete, so a failed import
  leaves nothing. Android shares a zip to the app (`ACTION_VIEW`, `ACTION_SEND`; the only other exported component is the PlaybackService, below) and asks
  before leaving the open library; loose audio files come through the picker only.
- **Song details**: title (device songs may repeat a title), artist, key, BPM and meter; the About sheet has Edit Details,
  Import Chart File, Edit Chart, Add Beat File and Remove.
- Nothing imported is uploaded anywhere. The person must have the right to use the audio (it stays on their device).
- **Chart**: import a ChordPro file (`.pro`, `.cho`, `.chordpro`, `.crd`, `.txt`), paste lyrics and chords, or write one in the ChordPro editor, always through a preview; a chart with no chord in brackets and no directive is plain text (monospaced, not transposed); a song with a chart and no stems can be created ("A Chart Without Stems").
- **Services**: not needed here (setlists on the device may come later).

### Android and the shared standalone rules
Android follows the iOS section "Standalone rules both apps follow (On This Device)" (iOS PR #166) and "Beat and chords files". Where it differs, and why:
- **Audio**: FLAC is kept; AIFF and CAF are iOS only (Android has no decoder for them).
- **Session token**: stored AES-256-GCM encrypted, with the key in the Android Keystore; the ciphertext is in private preferences. There is no Keychain and no "after first unlock" setting. Until the first unlock, Android's file-based encryption keeps app storage unreadable, so the app has no code for it.
- **Backup (UNCERTAIN, John decides)**: the whole app is excluded from cloud backup and device transfer (`allowBackup=false`, `fullBackupContent=false`, data-extraction rules exclude every domain). iOS excludes only the token, saved church answers and stems. So an Android reinstall or a new phone loses every device song, chart and beat file. Reason: one rule that cannot leak church content or the token. Option: allow backup of the device songs folder only.
- **Church content leaves the app nowhere**: no content provider, no FileProvider, no share or open-in of church files. Inbound share and "Open with" accept a zip only. `PlaybackService` is the one exported component besides the launcher activity (Media3's session filter); controllers other than the app and trusted system controllers may only play, pause and seek.
- **Chart editor**: church songs are read-only for every role (one rule, `ChartEditPolicy.canEdit`; the church path stays designed, not called: no server permission check, no chart upload). A chart in a zip that is too long or not text is counted as a skipped file; there is no chart scan budget.
- **Headers and lists**: Songs and Services both show the open library's name (or On This Device) as the title with the account button; a song row shows its key on the right. The account menu lists every church up to 4; from 5 it lists the open one, the 2 opened last (kept on the phone, forgotten at sign-out) and **All Churches**, a sheet with a search (`ChurchMenu`). Android keeps Material lists and sheets; iOS's grouped-card styling is not copied.
- **Rotation**: `MainActivity` declares `configChanges` for orientation, screen size, layout, keyboard and navigation, so turning the phone does not recreate the activity and dialogs, typed text and previews stay. Theme, language and font size changes still recreate it.
- **Wording**: "Edit" (not Rename) in the swipe and the About sheet; the swipe opens the same Edit Song Info dialog (title, artist, key).
- **Back button**: closes a sheet, then a picker, then leaves the page; in the editor it asks "Save your changes?". iOS has no hardware Back.
- **Storage rows**: a visible Delete button on each row and on folders that can't be opened, no swipe rows.
- **Pickers**: the system document picker; imports read content URIs, never file paths. Picked single audio files never carry a beat file (as on iOS); the song's "Add Beat File..." covers that.
- **Limits**: the shared decimal numbers (2,000,000,000 bytes per file, 8,000,000,000 per song, 1,000,000,000 free, 4,000,000,000 for the zip file, 5,000 entries, 64 stems); the zip cap is enforced while the shared file is copied.
- **Display names**: `DisplayName.clean` removes control and format characters (iOS turns controls into a space first); length and grapheme limits are the same. Fallbacks "Untitled" and "Stem N".
- **Network**: a `ConnectivityManager` default-network callback (validated internet capability); "foreground" is the RESUMED lifecycle state.
- **Words**: "this phone" where iOS says "this device".
- **Deleting a device song**: renamed into `.trash`, then emptied; a failed rename leaves the song intact and reports failure.
- **`song.json`**: v1 on Android had no `schemaVersion`, `added` as `addedAt` in epoch ms and beats in `beats.json`; it is read and rewritten as v2 (beats inside `song.json`).
- **Library switches** run on the model's own scope (`AppModel.run`), so a dialog leaving the screen cannot cancel them; the account menu lists On This Device and each church.
- **Beats and chords**: there is no beat editor and no tap tool. Android reads the beat-grid JSON, the chords JSON and the key file with the same rules and test vectors as iOS (`ChordsFile`, `BeatFile`), with the same entry points ("Add / Replace / Remove Chords File...", "· chords" in the summary). Chords are stored as `analysis.json` beside `song.json`.
  - Beats and chords past the song's end are trimmed by the measured length of the longest copied stem (`MediaExtractor`), as on iOS; a scan never trims by the file's own duration. Fewer than 2 beats left adds the song without beats.
  - A beat file in a zip is found after a single wrapper folder is removed (`Song/beats.json` works); the same wrapper rule as charts and audio. A UTF-8 byte-order mark before the JSON is accepted.
  - About sheet rows for a device song with stems: "Beat" (None, or "130 bpm · 4/4 · 696 beats"), "Add Beat File..." / "Replace Beat File...", "Remove Beat" (asks once). The preview is "Add Beat File" / "Replace Beat File" with Save / Replace / Cancel. An unreadable file shows on the song's page: "That isn't a beat file this app can read. Try another file."
  - A refused beat file in an import adds a line "<file>: <reason> The song was added without it."
- **Debug extras**: `import <zip or folder>` (also when signed in, once the device list shows) and `impulse <folder>` (logs where `impulse.wav` and `impulse.m4a` land; within 2 frames). Release builds ignore them. Exported components and the release manifest are checked in unit tests and again on the built release APK.
- **Cue at a minute boundary**: 59.96 s is written `1:00.0` on both (the iOS editor rounds to tenths first; a test pins it).
### ChordPro editor on the phone (device songs only)
Editing exists only for songs On This Device. **Church songs are read-only in the native apps**: no chart, key, title, beat, chord or
lyric edits, and no PUT to the server. The web app keeps editing them (editors and up). Android follows the same rule.
`ChartEditPolicy.canEdit(song, role)` (iOS kit) is the one switch every editor entry asks; today it is true only for a device song and
false for a church song whatever the role. The church path (editors and up, saving `chart.pro` with the API's `PUT`) is designed in
that file and switched off: it is not called and no code performs the PUT. A test pins that church songs are not editable for any role.
Entries on a device song's About sheet: a song with a chart shows **Edit Chart**, **Replace Chart…**, **Remove Chart** (asks once) and
**Edit Song Info** (title, artist, key); a song with no chart shows **Write a Chart** (a starter text), **Add a Chart…** and **Edit Song Info**.
The song page's empty state offers **Write a Chart** and **Add a Chart…**. A song that only has a chords file shows those chords until a
chart is written (a written chart wins).
The editor is the web's `ChartEditor` on a phone: the text with chords in brackets, sections (`{start_of_verse}`, `{comment}`), the key
and key changes (`{key}`, the "Key change" list), and **Mark Cue**, which puts `{cue: m:ss.s}` for the current playhead at the cursor
(only while the song is open in the player). A live preview shows the chart as the song page draws it (Edit and Preview tabs on a phone,
side by side on a wide screen). Cancel, Esc or swiping down with unsaved changes asks "Save your changes?". Saving uses the same
journalled, crash-safe chart write and rules as an import (512 KB cap, text rules); plain text stays allowed.
The web's Chords and Lyrics edit modes do not come to the apps.
### Beat and chords files (optional; a device song has them only from a file)
Most people only want a chart with lyrics and chords; the click and bars are extra. A song on this device has beats only when the
person provides a file the app can read: **a beat-grid JSON file and a chords JSON file (the formats read so far)**. More formats
may come; each app keeps one reader that can gain formats (iOS `BeatFile` with `BeatFileFormat`, `ChordsFile`). There is no hand-made
beat editor (no typed BPM, tap tempo or tap along): a typed BPM would start the first beat at 0, and most songs do not.
- **Beat-grid JSON**: `schemaVersion` 1, `audio.durationSeconds`, `summary.displayBpm`, `summary.meter.numerator` (beats per bar), and
  `beats`: rows `[seconds, downbeat (1 or 0), confidence?]` in time order. Other keys are ignored. Names seen: `beat_grid.json`,
  `beat.json`, `beats.json`; a file is recognised by its content (an object with a `beats` list), not its name.
- **Pickup counting** (the server's CLI counts the same way): beats before the first downbeat are the last beats of the bar before it,
  so with the first downbeat at index `f` and `m` beats per bar, beat `i < f` is beat `((m - f mod m + i) mod m) + 1` of its bar (beat
  `m - f + i + 1` when `f < m`). A file with no downbeat starts a bar on its first beat and every `m` beats after it. Stored as
  `downbeats` (indices of the beats that start a bar).
- **Validation (untrusted input)**: at most 2 MB and 20,000 rows. Any bad row refuses the whole file, with a message; nothing is
  dropped silently: a time that is not finite or is negative, times not strictly increasing (in whole ms), a flag that is not 0 or 1, a
  row that is not a list of at least 2 values. Meter 1 to 16 (missing = 4; anything else refuses). `displayBpm` 30 to 300 (missing = the
  median gap of the beats; anything else refuses). At least 2 beats. The one exception: beats after the song's length (the song's own
  length when known, else `audio.durationSeconds`) are trimmed, not an error. `schemaVersion` other than 1 is not this format.
- **Chords JSON** (`chords.json`, recognised by an object with a `chords` list): `qualities` (names) and `chords`: rows
  `[start s, end s, root 0-11 or -1 (no chord), quality index, confidence?]`. Any bad row refuses the whole file: times finite and
  non-negative, starts strictly increasing, end after start (whole ms), root outside -1 to 11, a quality index outside the list (for a
  chord with a root), a quality list that is not up to 64 strings. Chords that start after the song's length are trimmed. Max 20,000.
  Names: root + the quality's full name (simple and complex levels) or its triad (basic): maj ``/``, min `m`/`m`, dim `dim`/`dim`, aug
  `aug`/`aug`, maj6 `6`/``, min6 `m6`/`m`, 7 `7`/``, maj7 `maj7`/``, min7 `m7`/`m`, minmaj7 `m(maj7)`/`m`, dim7 `dim7`/`dim`, hdim7
  `m7b5`/`dim`, sus2, sus4; an unknown name is the bare root; root -1 is `N`. Spelling: flats for the keys F, Bb, Eb, Ab, Db, Gb major
  and their relative minors, else sharps; the key is the key file's (`key_analysis.json`: `summary.key.{name, pitchClass, mode}`, told
  apart by content), else the song's typed key, else sharps.
- **Where accepted**: a beat or chords file at the top level of an imported zip or folder, or in its top-level `stems` folder, is used
  automatically (first a beat grid, first chords file, first key file among the .json files there, usual names first; at most 12 are
  looked at). A file that is recognised but refused is not used and the scan warns with the file name and the reason. The import
  summary and Storage say so the same way ("12 stems · chart · beat · chords"). On a device song's page: "Add Beat File…" /
  "Replace Beat File…" / "Remove Beat" and "Add Chords File…" / "Replace Chords File…" / "Remove Chords". A picked file is read through the same
  reader and shown ("130 bpm · 4/4 · 696 beats", "42 chords · key G") to add (or replace) or cancel; a chords pick may include the key file.
  The pick is first copied to an app temporary file (regular files only, size-capped while copying, the provider's access closed) and only the
  copy is read. A file that can't be opened says "Couldn't open that file. Try another file."; one still in iCloud says to download it first.
  Every refusal message ends "Try another file." and says "has a mistake in it, so none of it was used" for a bad row. In an import the
  song is still added: the warning says "The song was added without it." instead. The scan of a zip or folder never trims by the file's own
  `audio.durationSeconds`; the read after the stems are copied trims by the measured song length.
- **Stored**: beats in `song.json` (`bpm`, `meter`, `beats` ms, `downbeats`), written through the same checked temporary-file-and-rename
  as every `song.json` change. Chords in `analysis.json` next to `song.json`, the shape church songs have (`v` 1, `key`, `bpm`,
  `beats` as `[ms, beat in bar]`, `chords` as `[start ms, end ms, basic, simple, complex, bass]`, empty `sections` and `lines`), written
  to `analysis.json.tmp`, read back, then renamed. The beats inside are refreshed from `song.json` whenever it is read.
- **What the page shows**: the same rule as for a church song: `chart.pro` when the song has one, else the chords (the analysis
  sheet), else "No Chart Yet". Without beats the Click is hidden in both libraries.
- Songs that got beats from the removed hand-made tools keep them (same stored shape; meter 1 to 16 is accepted).
### Splitting a song (planned, needs an account)

A stem-splitting service splits a recording into stems for a price per minute, and its key must stay on a server, so
splitting runs through our server with credits (see `docs/plan.md`). The result is an ordinary song in My Songs or a
church: stems and a manifest, no analysis (the service gives stems only), so beats and the chart come from the person
as for imported songs. Its stems are M4A (AAC), never converted: the players stream M4A as well as MP3, and there are no
drum parts.

## Platform look

- iOS: system navigation and tab bars, Liquid Glass for the docked player, page buttons and the section strip.
- iOS theme rules for new screens: colours only from `Theme` (`apps/ios/WorshipHub/Theme`), lists with `appList()`/`themedRow()`, sheets
  with `SheetBackground`, the main action `.buttonStyle(.primary)`, system bars left alone; see `apps/ios/README.md`, "Theme".
- Android: Material 3, tonal and mostly solid surfaces, a bottom navigation bar with a pill around the active tab, modal
  bottom sheets for the full player and pickers, and the system Back closes a sheet before it leaves the screen. Edge to
  edge with the system bars' insets. Text and controls follow the system font size.
- Colours: both apps use the web's two themes, Dark (default), Light and System, chosen in the account menu ("Appearance") and kept on the
  device. The values come from `contracts/theme-tokens.json` (made from the web `index.css` by `pnpm theme-tokens` in `apps/web`; a web
  test fails when it is out of date). A screen never holds a raw colour: iOS uses `Theme` (`apps/ios/WorshipHub/Theme`), Android
  `MaterialTheme.colorScheme` plus `WorshipHubTheme.colors`. Each app's tests compare its tokens with the file and check the web's contrast
  pairs (text 4.5, other 3). The serif font (Cormorant, OFL) is only for the "Worship Hub" wordmark beside the logo mark; the app icons are
  unchanged. Church colours still come later, and then follow the web rules (`apps/web/src/shared/theme.ts`: `foregroundOn`, `readableOn`).
- This repo is public: the look is our own. No other product's layout, copy, icons or colours (see
  `.kiro/steering/public-repo.md`).

## Testing

- Unit tests: the golden file (chords, charts, sheets), the mix rules, saved answers and stem storage (tidy by idle days
  and size, what is kept), and the API calls against a fake server (token from the header, only the API's own 401 signs out, offline-like failures
  keep the session, the church gate, the 14-day lapse, 409, 429).
- Against the local Worker: `pnpm dev:api --var DEV_LOGIN:on` in `apps/web` (after `pnpm build` once), then
  `POST /api/auth/dev/sign-in {churchId, role}` gives a token in `set-auth-token` (church ids: `GET /api/dev/people`).
  Debug builds read the API address and a starting token (iOS: `WORSHIPHUB_API_URL`, `WORSHIPHUB_TOKEN` and a few more in
  `apps/ios/README.md`; Android: the `apiUrl`, `token` and `tab` extras of `adb shell am start`, see `apps/android/README.md`).
  From an Android emulator the Mac's `127.0.0.1` is `10.0.2.2`.
- Offline in the simulator: stop the local Worker (offline mid-use, cold start offline), start it again (back online:
  its log shows `set-active` before the first church request), point `WORSHIPHUB_API_URL` at an address nothing
  answers, and `WORSHIPHUB_OFFLINE_AGE_DAYS=<n>` (iOS Debug) makes the server's last confirmation n days old to check the
  14-day lapse. `WORSHIPHUB_SWITCH=<church id>,device,wait,confirm` makes library choices as taps would.
- Then a real device. Offline: airplane mode, close the app, open it again.
- CI: each app's workflow runs only when that app or what it builds on changed: its own folder, `contracts/`, and the
  web API (`apps/web/src/api`, `src/shared`, `src/db`), never for docs alone (`.github/workflows/ios.yml`; Android's
  `android.yml` does the same with `apps/android/**`, and runs only on the maintainer's Mac while `ANDROID_CI` is on,
  else it is skipped; see "This Mac as the CI runner"). The web checks ("Lint, build and test", required to merge) always
  report, but only build and test when `apps/web/`, `contracts/` or `ci.yml` changed.

## This Mac as the CI runner

The iOS and Android checks can run on the maintainer's Mac, as a separate `ghrunner` macOS user (it uses the installed Xcode,
JDK 21 and Android SDK, and keeps its own Gradle caches, so a check takes seconds, not minutes). Pull requests from forks
never run there, and the repo asks for approval before any outside contributor's workflow runs. `scripts/runner`:

- `setup`: once, after creating the user (below): downloads, checks and registers the runner.
- `on`: starts it, and both checks run there. `off`: stops it; iOS goes back to GitHub's Mac runners, Android is skipped.
- `ios on|off`, `android on|off`: one check at a time (repo variables `IOS_RUNNER`, `ANDROID_CI`). `status` says which.

While it is on, the checks wait for this Mac: turn it off before you close the lid for long. Creating the user, once:

```sh
sudo sysadminctl -addUser ghrunner -fullName "GitHub runner"
sudo dscl . -passwd /Users/ghrunner "$(openssl rand -base64 24)"         # a password nobody knows: nobody logs in as it
sudo dscl . create /Users/ghrunner IsHidden 1                              # not on the login screen
scripts/runner setup                                                       # downloads (87 MB), checks and registers it
```

## Distribution (for now)

- iOS: a free Apple ID, installed from the Mac (an install lasts 7 days).
- Android: an APK the team installs directly; Google Play later (the account is registered, not as a trader, and Play
  needs testing on real phones first).

## Versions

- One version for both apps, `major.minor.patch`, chosen by hand: the minor for new features, the patch for fixes, below
  1.0 while the apps are in testing. Both apps carry the same number while they match in features. The first: `0.2.0`
  (songs on this device).
- Built only from `main` as it is on GitHub. The build number is the number of commits on `main`, so it only goes up.
- Each release is a git tag, `android-v<version>` (and `ios-v<version>`), so any build traces back to its commit. The Android app
  files and their "What's new" are shared privately, never as a GitHub release; iOS builds go to TestFlight
  (`apps/ios/scripts/release`, see `apps/ios/README.md`).
- The app shows "Version <version> (<build>)" at the bottom of the account menu.

## Standalone rules both apps follow (On This Device)

Built on iOS first (Dec 2026); the Android app follows these rules. Divergences are listed at the end.

- **One app, libraries switched between, never combined.** Signed out the app opens on On This Device. Signed in it opens the
  active church. The account menu lists the libraries (On This Device, then each church; "Sign In to a Church" when signed out);
  the list's title stays the plain library name (no title menu, so the shared screen keeps its look). A switch asks "Stop playing
  <title>?" exactly when a song is open and it does not belong to the library being opened (church to device, device to church,
  church A to church B, and signing in while a device song is open); a switch to the library the open song belongs to never asks.
  Every library switch advances a library token. A church loader captures the church id and the token before its first await and
  writes the screen or the offline cache only while both still hold, under the captured church's key (a slow church A answer is
  never saved as church B's copy, nor written after switching to the device).
- **One latest choice** (iOS `ChoiceQueue` over `LibraryToken`): every choice (a church, On This Device, sign-in, sign-out) advances the
  token when it is asked for, not when it starts. Church switches run one at a time in the order asked, but a queued one that was
  overtaken by a newer choice never starts, and one already running writes nothing to the screen or the cache. So church B, church C,
  then On This Device ends on the device with nothing of B or C shown or saved. On This Device applies at once (it needs no network).
- **A church switch is all or nothing.** The new church's account is fetched before the screen leaves its current library. If that
  fails after the server already moved, the church still on screen becomes the one to tell the server, and the gate puts the server
  back before the next church request (see "Offline rules"); the previous library and its offline copy stay. A switch overtaken after
  the server moved does the same. Offline, a church with a saved song list switches from its saved copy (see "Offline rules"). The church's songs list is
  cleared when the switch lands, so no other library's rows show. A signed-in person with no church can still choose On This Device.
- **Device songs stay out of church features**: never in services, the Home next-service card, live mode, church storage or any
  request to the server.
- **Id**: `dev_` + 24 chars of `0-9a-z`, checked with a loop (no regex). The folder name is the identity (`song.json` must hold the same id).
  Anything that starts with `dev_` is never sent to the server (songFile, songAudio, refresh, cache touch/remove refuse it).
- **`song.json`**: `id, title, artist?, key?, bpm?, meter?, beats? (ms ints), downbeats? (indices), added (epoch ms Int), stems[], schemaVersion (2)`.
  A file without a version is v1 (an older `addedAt` Date is read and rewritten as `added`). A newer version is shown as a broken
  row (Delete only) and never rewritten. Written through a temp file read back, then one rename.
- **Import**: scan first (summary "12 stems in 3 groups, 842 MB", title prefilled from the file or folder name), then copy. Build in
  `.staging/<uuid>`, verify, one rename into place. Stems are stored as `stems/NN.ext` (generated names; display name and group live in
  `song.json`). Copy with no-follow descriptors in 1 MB chunks, counting bytes. Limits: 64 stems, 5,000 scanned entries, 512 KB per chart,
  2 GB per stem, 8 GB per song, free space must stay 1 GB after the import (unknown free space = refused). Symlinks, hidden files, and
  non-audio files are skipped and reported only as "N files weren't imported". iCloud placeholders (`.name.icloud`) stop the import.
  Launch sweep: delete `.staging` and `.trash`, and `dev_*` folders with no `song.json` older than 1 hour; never delete a folder with an
  unreadable `song.json`. Stems are excluded from backup. Audio: wav, mp3, m4a, aac (iOS also aif, aiff, caf, flac).
- **Display names** (`DisplayName.clean`): NFC, remove control and format characters (bidi, zero-width), collapse whitespace, trim, at most
  100 grapheme clusters and 255 UTF-8 bytes; empty falls back to "Untitled" / "Stem N".
- **Zip rules (the contract; `java.util.zip` is too lenient to validate with)**: read the central directory only; the end record is the
  last one whose comment ends at the file end and whose directory ends where it starts; refuse ZIP64 (sentinels or locator), multi-disk,
  encryption bits (0, 6, 13), methods other than 0 and 8; checked offset arithmetic; local header must agree with the central one (flags,
  method, sizes, CRC; data descriptor 12 bytes with optional signature must equal the central values); data and descriptor ranges must
  not overlap and must end before the directory. Names: backslash is a separator, NFC; skip absolute, drive letters, `..`, empty parts,
  control/format characters, parts over 255 bytes, `__MACOSX`, hidden (`.x`), directories, Unix symlinks (host byte 3 only), non-audio
  and non-chart files; duplicates after NFC and case folding keep the first. Inflate counts bytes, stops at the declared size, checks
  CRC-32; a failure refuses the whole import and removes staging. No compression-ratio rule (silence compresses extremely). A single
  wrapper folder is stripped, then the first folder level is the group. A chart at the top (`.pro .cho .chordpro .crd`) is the chart.
- **Open in / share**: zips only. The app always imports into the device library (asks "Stop playing?" first when a church song is
  open). The app-owned copy is deleted when its import ends however it ends (imported, refused, failed, cancelled, or the
  "Stop playing?" answer was Cancel, or another import was busy). Only a zip inside the Documents Inbox or the app's `.incoming`
  folder is deleted (the exact canonical path); every other location is kept.
  Android: `ACTION_VIEW`/`SEND` with `application/zip`, copy the content URI to the cache, same importer, delete the cache copy.
- **Chart changes are journalled** (`DeviceLibrary`): replace writes `chart.pro.tmp` and reads it back, writes `chart.op` (operation and the
  key to set), renames over `chart.pro`, saves the key, removes the marker; remove renames to `chart.pro.trash`, deletes it, removes the
  marker. Before any read of a song a leftover marker is finished (never undone once the rename happened), a temp file with no marker is
  discarded, and a trashed chart with no live one and no marker is restored. A failure before the rename is undone and reported; the
  only valid chart is never deleted. Android needs the same.
- **Chart (stopgap, no editor yet)**: one `chart.pro` per song from Import a Chart File (`.pro .cho .chordpro .crd`, or `.txt` picked by
  hand) or Paste Lyrics & Chords, always through a preview with Save / Replace Chart. Text rule `ChartFileText.validate`: at most 512 KB
  before decoding, NUL refused, UTF-8, else UTF-16 with BOM, else Latin-1, control and format characters removed except newline, tab,
  return; empty refused. A chart with no chord in brackets and no `{directive}` is plain text, shown monospaced and not transposed
  (a bracket counts as a chord only if it parses as a strict chord name: `[Chorus]` is not). A chart-only song (title + chart, no stems)
  can be created; stems cannot be added to it later (a new song is imported instead). When the chart editor merges its save replaces this.
- **Beats (optional)**: without beats the Click is hidden, in both libraries (nothing is drawn in its place). Device songs get them from a
  beat file (see "Beat and chords files"). Time signature labels: `4/4`, `6/8`, `12/8`. Storage is integer milliseconds; the player uses seconds.
- **Partial restore**: a song whose `song.json` lists a stem that is missing has no audio at all (never a partial mix), shows as
  chart-only ("Stems missing" in Storage) and is not reopened in the player at launch.
- **Delete**: asks once, names the song and its size, permanent ("It will be deleted from this device and can't be recovered. Frees 142 MB.").
  The folder is renamed into `.trash` first; only then the player closes, the song's key/tempo settings go and the trash is emptied.
  Delete never full-swipes (swipe order: Edit, Delete; the long-press menu also has Edit…, which edits title, artist and key); Storage rows and a folder that can't be opened also have a visible ⋯ menu with Delete. A folder that can't be opened is deleted through the same confirmation
  ("Delete this song?", with its size). Deleting from the song page's About sheet closes the sheet and the page. Sign-out keeps device songs and their settings and global chart settings.
- **Storage screen**: first section On This Device (title, size, "12 stems · chart · beat · chords" / "Chart only" / "Stems missing" / "Can't open
  this song", or one "Nothing saved" row); church downloads are separate sections ("Church Downloads", with "Church downloads"
  = used of the 5 GB limit, so the limit never reads as the device's, then "Church Songs"); Remove All never touches device songs.

**Shared test vectors**: a beat file with rows every 0.5 s from 1.5 s, downbeats at rows 0 and 4, 9 rows, meter 4, `displayBpm` 120 = beats
1500 to 5500 ms, downbeats at indices 0 and 4 and 8, summary "120 bpm · 4/4 · 9 beats"; 10 rows with downbeats at 2 and 6 (meter 4) count
3, 4, 1, 2, 3, 4, 1, 2, 3, 4; 10 rows with downbeats at 4 and 8 (meter 4) have downbeats at 0, 4, 8; 20 rows every 0.5 s with a 5 s duration
keep the beats up to 5000 ms; a row `[-1, 0]`, `[1.0, 0]` after 2.5 s, `[0.1, 2]`, meter 0 or 17, `displayBpm` 29 or 301 refuse the file.
A chords file with qualities `["maj","min","7","maj7","min7","hdim7","foo"]` and rows `[0,2,7,0] [2,4,6,1] [4,6,10,2] [6,8,-1,0] [8,10,0,4]
[10,12,11,5] [12,14,1,6] [14,16,3,3]` spells `G F#m A#7 N Cm7 Bm7b5 C# D#maj7` in sharps and `G Gbm Bb7 N Cm7 Bm7b5 Db Ebmaj7` with a key file of F
major (pitch class 5); basic names are `G F#m A# N Cm Bdim C# D#`.
`ChartFileText.validate` accepts UTF-8 and UTF-16 with BOM, refuses a NUL byte and 512 KB + 1, removes U+202E;
`DisplayName.clean("a\u200Bb\u202Ec")` = "abc", empty = "Untitled" with fallback.

**Switching rules** (iOS, Android follows): the confirmation takes the pending switch in its own button action, before the dialog's dismissal callback can clear it (a Compose dismiss can run first). Going back to the church already on the account shows its saved songs at once, with or without signal (offline with nothing saved for it: "Nothing saved for <church> yet", the device library stays); switching to another church offline works from its saved copy (see "Offline rules") and a church with nothing saved shows "Nothing saved for <church> yet". A cancelled import scan writes nothing and keeps no plan. Church screens (services) are keyed by the active church and drop an answer that arrives after a switch.

**Android must change** to match: ids and `song.json` shape (`added` ms, `schemaVersion`), generated stem names, staged import and sweep,
delete via trash, the zip contract above, `DisplayName` rule, hidden Click without beats, no cookies, M4A impulse check (AAC priming
can differ between decoders: line up an m4a with the same track as a wav within 2 frames), new Compose screens in new files.
Add an import debug extra equivalent to iOS `WORSHIPHUB_IMPORT` (zip or folder path).

**iOS-only**: AIFF/CAF/FLAC; the share-sheet Inbox location on iOS 26 is unverified (nothing is deleted if it isn't the Inbox).

**Offline polish (iOS, Android follows)**: Storage names every song of every saved church list (read from disk, not from the screen's church list). A refused or failed church switch uses the alert only (no second inline message). Removal and lapse alerts live on the root view so they show on any screen. Every church loader (songs, services, a service, chart and analysis files, stems and manifests) that is first to find the person removed runs the same removal cleanup once: the client tells `onChurchRemoved` (the gate and the file loaders), and the app handles repeats within 5 s once. The removed church's songs leave the screen before the fallback church takes its place. Offline coverage is what was opened or kept ready (opened songs, the next service's songs, visited service pages); more prefetching is an open decision. A signed-in person who left on This Device gets it again on the next launch (`OfflinePrefs.onDevice`). Storage names the churches that keep a song; audio two churches share has its own song id in each, so it shows as two rows while the stem files are stored once (hard links) and counted once. Choosing the church already on the account while a switch to another church is waiting cancels that switch, and returning to it from This Device goes through the same serial queue (the server is told this church first), so an overtaken switch never answers under its name. The church picker shows a spinner on the church being switched to and "Nothing saved" on offline rows without a saved copy; an undownloaded song says "Not downloaded" in the dock. Remove All asks "Remove all church downloads? Songs on This Device stay." When the server ends the session (401, or the person was removed from the church the session was in) the app signs out, deletes the church downloads and shows a "Signed Out" alert (This Device songs stay); signing out oneself shows no alert. Open-in goes through the same choice claim as a library tap: a later choice overtakes a delayed import and its app-owned copy is deleted. A library choice (church, This Device, the current church) is counted the moment it is tapped or confirmed, before any background work starts, so a later tap always wins whatever order the work runs in; the "Switching to <church>…" note goes as soon as a later choice or sign-out replaces it. Actions that need the server (requesting a sign-in code, signing in, Refresh Song) say "You're offline." without signal; "Not saved yet. Connect once to open it." is only for something that was never saved. A church song that failed to open offline opens again by itself when the network comes back.

**Security (iOS, Android follows)**: the session token is in the Keychain as AfterFirstUnlockThisDeviceOnly (an older item is updated in place on read, nobody is signed out). Church content never leaves the app (no share, export or Files exposure; `LSSupportsOpeningDocumentsInPlace` false, no file sharing). Saved answers are excluded from backup and written with protection until first unlock; stems live in Caches (not backed up). No in-app Face ID lock (the system's per-app "Require Face ID" covers it). Follow-up (needs server work): "Sign out of all devices" on the web, to end a lost phone's session.

## Android must change
Android follows the iOS change to beats: drop the hand-made beat tools (the beat sheet with typed BPM, tap tempo, tap along, nudge and
preview, and their entry points in the player and the song's About sheet, with their tests); keep songs that already have beats saved
by them. Add the same readers for "Beat and chords files" (one place that can gain formats), with the same validation and the shared
test vectors above; use a beat or chords file in an imported zip or folder (top level or `stems`) and say so in the import summary;
add "Add / Replace / Remove Beat File…" and "… Chords File…" to a device song's page with the same preview before saving, and store the
chords as `analysis.json` beside `song.json` (same shape and checked write); draw the chords when the song has no chart of its own.
