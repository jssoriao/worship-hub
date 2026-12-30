# Native apps: what iOS and Android do the same way

The iPhone/iPad app (`apps/ios`, SwiftUI) came first; the Android app (`apps/android`, Kotlin and Jetpack Compose) follows
it. This file holds the decisions both apps share, so they behave the same. Each app looks native to its platform (iOS:
system bars and Liquid Glass; Android: Material 3, see "Platform look"), but the screens, words, rules and behaviour are
the ones below. When a decision changes, change it here in the same pull request.

v1 is for the worship team: practise with the stems, read charts, see services, and use all of it offline. The apps edit
only ChordPro charts (see "ChordPro editor on the phone") and the beats of a song on the device; the rest of editing (chords and
lyrics from the analysis, sections, services, members) stays on the web.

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
- 401 on any call: the session ended, forget the token and show sign-in. 409 `no-active-church`: show the church picker.
  429: "Too many tries".
- Sign-out ends the session on the server (best effort) and removes everything saved for the person: saved answers,
  stems, per-song settings.
- A fresh install starts signed out, even if the platform kept the secure store from an earlier install.

## Screens

- Two tabs: **Songs** and **Services** (bottom navigation; a sidebar on tablets where the platform does that).
- **Songs**: the active church's songs (title, then artist and key; a mark on the one open in the player), with search
  and pull to refresh. The title bar is the church's name. Its account menu: the email, Switch Church (when there are
  several), Storage, Sign Out.
- **Song page** (from Songs or a service): the song's chart (see "Charts") with a key bar at the bottom, and Play. A song
  opened from a service starts in that service's key (`Chords.serviceShift(songKey:serviceKey:)` on iOS) unless a key is
  already saved for the song.
- **Services**: "Coming Up" and "Earlier", each service with its name (title, or the day) and "Sun, Jan 3, 2027 ·
  9:30 AM · 3 songs". A service: its order (headers, songs with the key they are played in and their notes and links,
  other items) and its assignments apart. A song line opens the song page.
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
- **Tidying** (on launch): songs not played for 5 days go, then the least recently played while over 1 GB. The next
  service's songs and the open song stay.
- **The next service**: its songs' charts, analyses and manifests are saved ahead (small); their stems download only when
  a song is opened. Nobody is asked to download a service.
- **Storage** (account menu, low key): Quality, Stems on Mobile Data, space used of 1 GB, and each song on the device
  with its size, what it has (stems and qualities, chart, lyrics), when it was downloaded and last played. Swipe (or a
  button) to remove one; Remove All.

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
  shown for it, as what only a device has (rename, import, remove, beats) is not shown for a church song. Opening a
  library closes the song open from the other one.

### On this device (no account)

- **Import** multitrack stems the person already has: a folder or a zip, or files picked from Files (iOS) / the system
  file picker (Android), or shared to the app. WAV, MP3, M4A/AAC and FLAC on both; AIFF and CAF on iOS only (Android
  has no decoder for them). A folder's subfolders are groups, as in a published song. One song per import; the
  stems take their names from the files and are put in band order. Copied into the app's own storage (iOS Application
  Support, Android app files), never its cache: these are the person's songs, so tidying (5 days, 1 GB) never removes
  them; Storage shows them apart and removes one only when asked.
- **Android import checks**: a zip is copied to a temporary file in the app's cache and read from its central directory
  by the app's own reader (a name with `..`, an absolute name, a drive letter, control or format characters, a part over 255 bytes, or a symlink is skipped and counted, never read; `__MACOSX`, dot files and non-audio entries are skipped too, all reported as "N files weren't imported"; the first folder level groups the stems). At most 64
  stems, 2 GiB per file, 8 GiB per song (the zip's copy and its inflated bytes share that budget) and 5000 zip entries; the phone must keep 1 GB free; a file must start like its extension says (WAV, MP3 frame or ID3, AAC
  ADTS, M4A, FLAC). A song is written to a staging folder and moved into place when complete, so a failed import
  leaves nothing. Android shares a zip to the app (`ACTION_VIEW`, `ACTION_SEND`; no other component is exported) and asks
  before leaving the open library; loose audio files come through the picker only.
- **Song details**: title (device songs may repeat a title), artist, key, BPM and meter; the About sheet has Edit Details,
  Import Chart File, Edit Chart, Beats and Remove.
- Nothing imported is uploaded anywhere. The person must have the right to use the audio (it stays on their device).
- **Chart**: import a ChordPro file (`.pro`, `.cho`, `.chordpro`, `.crd`, `.txt`), paste lyrics and chords, or write one in the ChordPro editor, always through a preview; a chart with no chord in brackets and no directive is plain text (monospaced, not transposed); a song with a chart and no stems can be created ("A Chart Without Stems").
- **Services**: not needed here (setlists on the device may come later).

### Android and the shared standalone rules
Android follows the iOS section "Standalone rules both apps follow (On This Device)" (iOS PR #166). Where it differs:
- Audio: FLAC is kept; AIFF and CAF are iOS only (no Android decoder).
- Display names: `DisplayName.clean` drops control characters (iOS turns them into a space); the title fallback is "Untitled", stems "Stem N".
- No downbeat chooser: the first beat is bar 1 (a nudge keeps bar lines); the meters offered are 2, 3, 4, 5, 6, 7, 9, 12 (iOS allows 2 to 16, Android stops at 12).
- No separate zip cap (iOS `maxZipBytes`) and no chart scan budget; the zip's copy shares the 8 GB budget.
- Android has a chart editor (iOS: stopgap, none yet). A chart in a zip that is too long or not text is counted as a skipped file.
- `song.json` v1 on Android: no `schemaVersion`, `addedAt` in epoch ms, beats in `beats.json`; read and rewritten as v2 (beats inside `song.json`).
- Heard position of a tap: the output's presentation timestamp (`AudioTrack.getTimestamp`) at the touch event's time, which equals position minus (now - event) minus output latency and I/O buffer.
- Library switches run on the model's own scope (`AppModel.run`), so a dialog leaving the screen cannot cancel them; the account menu lists On This Device and each church.
- Tap tempo needs 3 taps, restarts after a gap over 2 s; a tap-along grid continues at the median of the last 8 gaps (as iOS).
- Debug extras: `import <zip or folder>` (also when signed in, once the device list shows) and `impulse <folder>` (logs where `impulse.wav` and `impulse.m4a` land; within 2 frames).
- PlaybackService is exported (Media3's session filter) so the system controls reach it; `onConnect` gives other controllers play, pause and seeking only.
- iOS bug to fix there (not touched): the cue written at a minute boundary reads `0:60.0` for 59.96 s; Android gives `1:00.0`.
### ChordPro editor on the phone (everyone)

The first editing tool in the apps, for device songs and for church songs (editors and up, saved with the API's
`PUT chart.pro`, as on the web; the permission is the server's answer, never a role name, and with no network a church
chart cannot be edited). It is the web's `ChartEditor` on a phone: the text with chords in brackets, sections
(`{start_of_verse}`, `{comment}`), the key and key changes (`{key}`, the "Key change" list), and **Mark cue**, which puts
`{cue: m:ss}` for the current playhead at the cursor (a cue per section, or per line for those who want finer follow).
The editor is full screen, with the tab bar and the play bar hidden and its own mini transport; Save stores and closes it,
Back or Cancel with unsaved text asks "Save your changes?" (Save, Don't Save, Cancel), and so does anything else that would
leave (a library switch, a shared zip, sign-out). A chart is at most 512 KiB on the device and 200 KiB for a church; NUL
and bidirectional control characters are refused; line endings are normalised. An imported chart file shows a preview
first (Cancel, Save or Replace Chart) and is not applied until then. A blank chart deletes the chart of a device song and
is refused for a church song. The web's Chords and Lyrics edit modes come to the apps later, not now.

### Beats (optional, off unless the person sets them)

Most people only want a chart with lyrics and chords; the click and bars are extra.

- **BPM and time signature**: typed, or the BPM tapped while listening ("Tap tempo"). The first beat is tapped (or the
  song's start is used), and a steady grid is made from it.
- **Tap along** (optional): tap every beat through the song, for songs whose tempo changes; the taps become the grid.
- Stored like the manifest's `music` (beats, downbeats, bpm, meter) in `beats.json` next to `song.json` (bpm and meter
  are also in `song.json`), so the click and the player work as they do for church songs. Tap Along needs at least 8
  taps and carries the last tempo to the end of the song; typing a value after taps discards the taps. The click is
  heard while editing and the saved grid comes back on Cancel. The Click button shows only for a song that has beats.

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
  and size, what is kept), and the API calls against a fake server (token from the header, 401 signs out, 409, 429).
- Against the local Worker: `pnpm dev:api --var DEV_LOGIN:on` in `apps/web` (after `pnpm build` once), then
  `POST /api/auth/dev/sign-in {churchId, role}` gives a token in `set-auth-token` (church ids: `GET /api/dev/people`).
  Debug builds read the API address and a starting token (iOS: `WORSHIPHUB_API_URL`, `WORSHIPHUB_TOKEN` and a few more in
  `apps/ios/README.md`; Android: the `apiUrl`, `token` and `tab` extras of `adb shell am start`, see `apps/android/README.md`).
  From an Android emulator the Mac's `127.0.0.1` is `10.0.2.2`.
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
  files and their "What's new" are shared privately (a link in the team chat), never as a GitHub release; iOS builds go to TestFlight
  (`apps/ios/scripts/release`, see `apps/ios/README.md`).
- The app shows "Version <version> (<build>)" at the bottom of the account menu.
