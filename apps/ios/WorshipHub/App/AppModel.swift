import Foundation
import Observation
import UIKit
import WorshipHubKit

/// What the app shows, and the calls behind it. One for the whole app.
@MainActor @Observable
final class AppModel {
  enum Phase: Equatable {
    case starting
    case signedOut
    /// signed in, but the session has no church yet (or the one it had is gone)
    case choosingChurch
    case ready
  }

  private(set) var phase: Phase = .starting
  private(set) var account: Account?
  private(set) var churches: [Church] = []
  private(set) var songs: [Song] = []
  private(set) var loadingSongs = false
  /// The last failure, shown where it happened; cleared by the next try.
  var problem: String?
  /// the full player is open over the screens (the docked bar opens it)
  var showingPlayer = false
  /// a song whose page should open (in the Songs tab), asked for by the player's Chart button
  var songPageRequest: Song?

  /// Closes the player and opens the song's page, with its chart.
  func openSongPage(_ song: Song) {
    showingPlayer = false
    songPageRequest = song
  }
  /// the next service (its songs are kept on the device)
  private(set) var nextService: Service?

  let api: WorshipHub
  /// the API's small answers, kept for showing at once and offline
  let saved = SavedStore()
  let files: StemFiles
  /// songs on this device only: no account, outside every church
  let device = DeviceLibrary()
  /// a signed-in person chose this device's songs instead of a church
  private(set) var onDevice = false {
    didSet {
      // the automatic fallback below is not the person's choice: it is not remembered
      if !applyingFallback { OfflinePrefs.onDevice = onDevice; fellBack = false }
    }
  }
  private var applyingFallback = false
  /// On This Device is shown only because the church had nothing saved and the network was down; the church comes back with the network
  private var fellBack = false
  /// the church a switch is waiting for (the offline note says so)
  private(set) var switchingTo: String?
  /// the sign-in screen, over the device's songs
  var showingSignIn = false

  /// The device's songs are on screen: nobody is signed in, or the person chose them.
  var showingDevice: Bool { phase == .signedOut || onDevice }
  var isSignedIn: Bool { account != nil }
  /// the open song, playing on every screen
  let player: PlayerModel
  private var preparing: Task<Void, Never>?
  private var lastLoad = Date.distantPast

  init(api: WorshipHub) {
    self.api = api
    files = StemFiles(api: api)
    player = PlayerModel(api: api, saved: saved, files: files, device: device)
    // the last library is the one that opens again (a signed-in person who left on This Device)
    onDevice = api.hasSession && OfflinePrefs.onDevice
    Connection.shared.onReconnect = { [weak self] in Task { await self?.reconcile(); self?.player.retryAfterReconnect() } }
    // any church request that finds the person removed (first after the network came back) runs the one cleanup
    api.onChurchRemoved { [weak self] id in Task { @MainActor in await self?.churchRemoved(id) } }
  }

  // MARK: This device's songs
  /// Which library's answers may still be written: advanced on every switch (device, church, sign-in, sign-out). Every loader
  /// captures it before its first await and writes only if it is still current.
  private(set) var libraryToken = LibraryToken() { didSet { preparing?.cancel() } }
  /// A switch that waits for "Stop playing?" (a song is playing and the library would change under it).
  enum SwitchRequest: Equatable { case device, church(Church), signIn, openIn }
  var switchRequest: SwitchRequest?
  /// the library the open song belongs to (nil: no song is open)
  private var openSongLibrary: LibraryContext? {
    player.song.map { $0.isOnDevice ? .device : .church(account?.activeChurchId ?? "") }
  }
  /// Asks "Stop playing?" when the open song does not belong to the library about to open.
  func requestSwitch(_ request: SwitchRequest) {
    let destination: LibraryContext? =
      switch request {
      case .device, .openIn: .device
      case .church(let church): .church(church.id)
      case .signIn: nil
      }
    if SwitchPolicy.needsPrompt(open: openSongLibrary, destination: destination) {
      switchRequest = request
    } else {
      begin(request)
    }
  }
  /// The choice is counted here, in the order the person made it, before any task runs (a later choice then overtakes this one
  /// whatever order the tasks start in).
  private func begin(_ request: SwitchRequest) {
    let claim = claim(request)
    Task { await perform(request, claim: claim) }
  }
  /// nil: the request changes no library (sign-in screen, or the current church already on screen).
  private func claim(_ request: SwitchRequest) -> LibraryToken? {
    switch request {
    case .signIn: return nil
    case .church(let church) where church.id == activeChurch?.id && !onDevice && switchingTo == nil: return nil
    default: break
    }
    libraryToken.advance()
    // a switch this choice cancels no longer says "Switching to…"
    if case .church(let church) = request, church.id != activeChurch?.id { switchingTo = church.name } else { switchingTo = nil }
    return libraryToken
  }
  /// Takes the request in the button's own action (before the dialog's dismissal can clear it), then switches.
  func confirmSwitch() {
    guard let request = switchRequest else { return }
    switchRequest = nil
    begin(request)
  }
  func cancelSwitch() {
    // the delivered zip is left where it is, but it no longer waits for the next import
    if switchRequest == .openIn {
      // an app-owned copy of the zip (Inbox or .incoming) goes; a file the person owns is never touched
      if let copy = pendingImport?.cleanup { try? FileManager.default.removeItem(at: copy) }
      pendingImport = nil
    }
    switchRequest = nil
  }
  private func perform(_ request: SwitchRequest, claim: LibraryToken?) async {
    switch request {
    case .device: await openDevice(claimed: claim)
    case .church(let church):
      if church.id == activeChurch?.id {
        // the church already on the account: its saved copy shows at once, with or without signal.
        // A switch to another church still waiting is cancelled by this choice (it is a later choice).
        if onDevice {
          let hasSaved = await saved.entry(savedKey(SavedKey.songs)) != nil
          if let message = OfflineSwitch.returnRefusal(churchName: church.name, hasSavedSongs: hasSaved, offline: offline || !Connection.shared.online) {
            switchFailureTitle = "Can't Switch"
            switchFailure = message
            return
          }
        } else if claim == nil {
          return
        }
        await returnToActive(church, claimed: claim)
      } else {
        await choose(church, claimed: claim)
      }
    case .signIn:
      if !isSignedIn { showingSignIn = true }
    case .openIn: await openDevice(claimed: claim)
    }
    if request == .openIn {
      if claim.map(libraryToken.isCurrent) ?? true {
        await startPendingImport()
      } else {
        // a later choice overtook the import: an app-owned copy goes, a file the person owns is never touched
        if let copy = pendingImport?.cleanup { try? FileManager.default.removeItem(at: copy) }
        pendingImport = nil
      }
    }
  }
  /// Shows the device's songs (and closes a church's open song).
  func openDevice(claimed: LibraryToken? = nil) async {
    if let claimed {
      guard libraryToken.isCurrent(claimed) else { return }
    } else {
      libraryToken.advance()
      switchingTo = nil
    }
    loadingSongs = false
    nextService = nil
    problem = nil
    if player.song.map({ !$0.isOnDevice }) == true {
      player.close()
      showingPlayer = false
    }
    songPageRequest = nil
    if isSignedIn {
      onDevice = true
      // a signed-in person with no church yet leaves the church picker for their device songs
      if phase == .choosingChurch { phase = .ready }
    }
    await reloadDevice()
  }
  /// Back to the church already on the account, in the same order as every other choice: the server is told this church first
  /// (so an overtaken switch to another church can never answer under its name), then the saved list shows.
  private func returnToActive(_ church: Church, claimed: LibraryToken?) async {
    problem = nil
    switchFailure = nil
    if claimed == nil { libraryToken.advance(); switchingTo = nil }
    let token = claimed ?? libraryToken
    await switches.run(captured: token, current: { self.libraryToken }) {
      self.api.wantChurch(church.id)
      if !self.offline && Connection.shared.online { try? await self.api.ensureChurch() }
      guard self.libraryToken.isCurrent(token) else { return }
      await self.showSavedChurch(token: token)
    }
  }
  /// Leaves the device library (or a switch still waiting) for the active church, from its saved list; the list refreshes when there is signal.
  private func showSavedChurch(token: LibraryToken) async {
    if player.song?.isOnDevice == true {
      player.close()
      showingPlayer = false
    }
    songPageRequest = nil
    onDevice = false
    nextService = nil
    problem = nil
    let cached = Self.sorted(await savedValue([Song].self, SavedKey.songs) ?? [])
    guard libraryToken.isCurrent(token) else { return }
    songs = cached
    phase = .ready
    await loadSongs()
  }
  /// Shows the active church again, from the saved list first.
  func showChurch() async {
    guard let church = activeChurch else { return }
    await choose(church)
  }
  private func reloadDevice() async {
    let token = libraryToken
    let found = await device.songs().map(\.song)
    guard libraryToken.isCurrent(token), showingDevice else { return }
    songs = Self.sorted(found)
    problem = nil
    // the song that was open last time comes back to the dock, not playing
    if player.song == nil, let last = PlayerModel.lastSongId, let song = songs.first(where: { $0.id == last }), song.hasStems { player.open(song) }
    await loadBroken()
  }
  /// folders of the device library that can't be opened (shown with Delete only)
  private(set) var brokenDevice: [DeviceID] = []
  private func loadBroken() async {
    var ids: [DeviceID] = []
    for case .broken(let id, _) in await device.list() { ids.append(id) }
    brokenDevice = ids
  }
  /// Both libraries by title, one rule.
  static func sorted(_ songs: [Song]) -> [Song] {
    songs.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
  }
  // MARK: Importing
  struct ImportState {
    enum Stage { case scanning, ready, copying(done: Int64, total: Int64) }
    var stage: Stage
    var summary = ""
    var warnings: [String] = []
    var title = ""
  }
  private(set) var importing: ImportState?
  /// the line shown after an import (or why it failed)
  var importResult: String?
  private var importPlan: ImportPlan?
  private var importScope: [URL] = []
  private var importTask: Task<Void, Never>?
  /// advanced when a scan starts or is cancelled: a scan that finds it changed has been cancelled and writes nothing
  private var scanGeneration = 0
  /// the app-owned copy of the zip this import came from (deleted when this import ends, never another's)
  private var importCleanup: URL?
  /// an Open-in zip waiting for the device library
  private(set) var pendingImport: OpenInDecision?
  private func releaseImport() {
    importPlan?.close()
    importPlan = nil
    for url in importScope { url.stopAccessingSecurityScopedResource() }
    importScope = []
    importTask = nil
    importing = nil
    #if os(iOS)
      UIApplication.shared.isIdleTimerDisabled = false
    #endif
  }
  /// Reads what was picked (nothing is copied yet) and shows "12 stems in 3 groups, 842 MB".
  func scanImport(_ urls: [URL], zip: Bool = false, cleanup: URL? = nil) async {
    guard importing == nil else { importResult = ImportError.busy.localizedDescription; return }
    importResult = nil
    importCleanup = cleanup
    importing = ImportState(stage: .scanning)
    scanGeneration += 1
    let generation = scanGeneration
    importScope = urls.filter { $0.startAccessingSecurityScopedResource() }
    do {
      let source: ImportSource
      if zip, urls.count == 1 {
        source = .zip(urls[0])
      } else if urls.count == 1, (try? urls[0].resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true {
        source = .folder(urls[0])
      } else if urls.count == 1, urls[0].pathExtension.lowercased() == "zip" {
        source = .zip(urls[0])
      } else {
        source = .files(urls)
      }
      let plan = try await device.scan(source)
      guard generation == scanGeneration, importing != nil else {
        // cancelled while scanning: nothing is kept
        plan.close()
        return
      }
      importPlan = plan
      importing = ImportState(stage: .ready, summary: plan.summary, warnings: plan.warnings, title: plan.suggestedTitle)
    } catch {
      guard generation == scanGeneration, importing != nil else { return }
      importResult = error.localizedDescription
      // a zip that can't be imported is not kept
      removeImportCopy()
      releaseImport()
    }
  }
  private func removeImportCopy() {
    if let url = importCleanup { try? FileManager.default.removeItem(at: url) }
    importCleanup = nil
  }
  /// Copies the scanned files into a new song of this device and opens its page.
  func runImport(title: String) {
    guard let plan = importPlan, importing != nil, importTask == nil else { return }
    #if os(iOS)
      UIApplication.shared.isIdleTimerDisabled = true
    #endif
    let token = libraryToken
    importing?.stage = .copying(done: 0, total: plan.totalBytes)
    importTask = Task {
      var background = UIBackgroundTaskIdentifier.invalid
      background = UIApplication.shared.beginBackgroundTask(withName: "import") { [weak self] in
        Task { @MainActor in self?.cancelImport() }
      }
      defer { if background != .invalid { UIApplication.shared.endBackgroundTask(background) } }
      do {
        let (entry, report) = try await device.importSong(plan, title: title) { [weak self] done, total in
          Task { @MainActor in
            guard let self, self.importing != nil else { return }
            self.importing?.stage = .copying(done: done, total: total)
          }
        }
        removeImportCopy()
        releaseImport()
        // the list shows only if this library is still on screen
        if libraryToken.isCurrent(token), showingDevice {
          await reloadDevice()
          if let song = songs.first(where: { $0.id == entry.id }) { songPageRequest = song }
        }
        importResult = ["Added to On This Device.", report.line].compactMap { $0 }.joined(separator: " ")
      } catch {
        removeImportCopy()
        releaseImport()
        if (error as? ImportError) != .cancelled { importResult = error.localizedDescription }
      }
    }
  }
  #if DEBUG
    /// Simulator testing: WORSHIPHUB_SWITCH=<steps> chooses libraries as a tap would, after the start. Steps, comma separated:
    /// `device`, a church id, `confirm` (Stop and Switch) or `wait` (2 seconds). Steps with no `wait` between them are asked for at once (quick taps).
    func debugSwitches(_ steps: String) async {
      while phase == .starting { try? await Task.sleep(for: .milliseconds(200)) }
      try? await Task.sleep(for: .seconds(2))
      for step in steps.split(separator: ",").map(String.init) {
        switch step {
        case "wait": try? await Task.sleep(for: .seconds(2))
        case "device": requestSwitch(.device)
        // "Stop and Switch" in the Stop playing? prompt
        case "confirm": confirmSwitch()
        default: if let church = churches.first(where: { $0.id == step }) { requestSwitch(.church(church)) }
        }
      }
    }
    /// Simulator testing: import a zip or folder into the device library without the picker.
    func debugImport(_ url: URL, title: String) async {
      if phase == .starting { try? await Task.sleep(for: .seconds(1)) }
      await openDevice()
      await scanImport([url], zip: url.pathExtension.lowercased() == "zip")
      // WORSHIPHUB_IMPORT_HOLD: stop at the summary sheet (to look at it)
      if ProcessInfo.processInfo.environment["WORSHIPHUB_IMPORT_HOLD"] != nil { return }
      runImport(title: title)
    }
  #endif
  func cancelImport() {
    scanGeneration += 1
    importTask?.cancel()
    if importTask == nil {
      // cancelled before copying: an app-owned copy of the zip goes, a file the person owns stays
      removeImportCopy()
      releaseImport()
    }
  }
  /// A zip handed to the app by the system (Open in…). Always imported into the device library.
  func openIn(_ url: URL) {
    let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
    let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    guard let decision = OpenInPolicy.evaluate(
      url, inboxRoot: documents.appendingPathComponent("Inbox", isDirectory: true),
      incomingRoot: support.appendingPathComponent("device-library/.incoming", isDirectory: true)
    ) else { return }
    guard importing == nil else {
      importResult = ImportError.busy.localizedDescription
      if let copy = decision.cleanup { try? FileManager.default.removeItem(at: copy) }
      return
    }
    pendingImport = decision
    if SwitchPolicy.needsPrompt(open: openSongLibrary, destination: .device) {
      switchRequest = .openIn
    } else {
      begin(.openIn)
    }
  }
  func startPendingImport() async {
    guard let decision = pendingImport else { return }
    pendingImport = nil
    if !showingDevice { await openDevice() }
    await scanImport([decision.source], zip: true, cleanup: decision.cleanup)
  }
  // MARK: Changing device songs
  func deviceChanged(_ id: String) async {
    chartRevision[id, default: 0] += 1
    await reloadDevice()
  }
  func updateDeviceSong(_ song: Song, title: String, artist: String, key: String) async -> String? {
    do {
      try await device.update(song.id, title: title, artist: artist, key: key)
      await deviceChanged(song.id)
      if let renamed = songs.first(where: { $0.id == song.id }) { player.rename(renamed) }
      return nil
    } catch { return error.localizedDescription }
  }
  func deleteDeviceSong(_ song: Song) async {
    do {
      try await device.delete(song.id) { @MainActor [self] in
        if player.song?.id == song.id {
          player.dismiss()
          showingPlayer = false
        }
        if PlayerModel.lastSongId == song.id { PlayerModel.lastSongId = nil }
        SongPrefs.forget(song.id)
      }
      songPageRequest = nil
      await reloadDevice()
    } catch {
      problem = "Couldn't delete this song."
    }
  }
  func deleteBroken(_ id: DeviceID) async {
    try? await device.delete(id.value)
    await reloadDevice()
  }
  /// Keeps `data` as the song's chart; returns the text kept, or why not.
  func importDeviceChart(_ song: Song, _ data: Data) async -> Result<String, ImportError> {
    do {
      let text = try await device.importChart(song.id, data)
      await deviceChanged(song.id)
      return .success(text)
    } catch { return .failure(error as? ImportError ?? .damaged) }
  }
  /// Whether the chart editor may open for this song (the one policy: only songs on this device today).
  func canEditChart(_ song: Song) -> Bool { ChartEditPolicy.canEdit(song, role: nil) }
  /// Saves the editor's text as the song's chart through the same journalled write as an import.
  func saveDeviceChartText(_ song: Song, _ text: String) async -> Result<String, ImportError> {
    guard canEditChart(song) else { return .failure(.damaged) }
    return await importDeviceChart(song, Data(text.utf8))
  }
  func removeDeviceChart(_ song: Song) async {
    try? await device.removeChart(song.id)
    await deviceChanged(song.id)
  }
  func createChartOnly(title: String, data: Data) async -> ImportError? {
    do {
      let entry = try await device.createChartOnly(title: title, chart: data)
      if !showingDevice { await openDevice() }
      await reloadDevice()
      if let song = songs.first(where: { $0.id == entry.id }) { songPageRequest = song }
      return nil
    } catch { return error as? ImportError ?? .damaged }
  }
  /// Sets (or clears) a device song's beats; an open song reopens so the click follows.
  func saveBeats(_ song: Song, _ music: BeatSet?) async -> String? {
    do {
      try await device.saveBeats(song.id, music)
      await deviceChanged(song.id)
      if player.song?.id == song.id { player.reopen() }
      return nil
    } catch { return error.localizedDescription }
  }
  func deviceEntry(_ song: Song) async -> DeviceLibrary.Entry? { await device.entry(song.id) }
  func deviceChart(_ song: Song) async -> String? { await device.chart(song.id) }
  struct DeviceRow: Identifiable {
    let id: String
    let title: String
    let detail: String
    let bytes: Int64
    let song: Song?
    let broken: DeviceID?
  }
  /// The device library for the Storage screen: every song with its size, and folders that can't be opened.
  func deviceRows() async -> [DeviceRow] {
    var rows: [DeviceRow] = []
    for item in await device.list() {
      switch item {
      case .song(let entry):
        var parts: [String] = []
        if entry.stemsMissing { parts.append("Stems missing") } else if entry.stems.isEmpty { parts.append("Chart only") } else { parts.append("\(entry.stems.count) stem\(entry.stems.count == 1 ? "" : "s")") }
        if entry.hasChart && !entry.stems.isEmpty { parts.append("chart") }
        if entry.music != nil { parts.append("beat") }
        if entry.hasAnalysis { parts.append("chords") }
        rows.append(DeviceRow(id: entry.id, title: entry.title, detail: parts.joined(separator: " · "), bytes: await device.size(entry.id), song: entry.song, broken: nil))
      case .broken(let id, let bytes):
        rows.append(DeviceRow(id: id.value, title: "Can't open this song", detail: "Delete it to free the space", bytes: bytes, song: nil, broken: id))
      }
    }
    return rows.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
  }
  func deviceBytes(_ song: Song) async -> Int64 { await device.size(song.id) }
  func brokenBytes(_ id: DeviceID) async -> Int64 { await device.size(id.value) }
  func deviceDuration(_ song: Song) async -> Double? { await device.duration(song.id) }
  /// Where an answer about the active church is saved (a church switch never shows another church's copy).
  func savedKey(_ name: String) -> String { "\(account?.activeChurchId ?? "none")/\(name)" }

  /// Every song title this device can name: the saved song list of each church, this device's own songs, and what is on screen. The storage
  /// list uses it, because it shows what is saved for the church while the screen may be showing this device's songs (or the other way round).
  func knownTitles() async -> [String: String] {
    var titles: [String: String] = [:]
    // the saved song list of every church this person is in: files are kept by song id, whichever church the song belongs to
    titles = await saved.savedSongTitles()
    // this device's readable songs (a folder that can't be opened has no title)
    for case .song(let song) in await device.list() { titles[song.id] = song.title }
    for song in songs { titles[song.id] = song.title }
    return titles
  }
  /// The names of the churches that keep each saved song (the storage list says whose copy a row is).
  func savedSongChurchNames() async -> [String: [String]] {
    let names = Dictionary(churches.map { ($0.id, $0.name) }, uniquingKeysWith: { a, _ in a })
    return await saved.savedSongChurches().mapValues { $0.compactMap { names[$0] }.sorted() }
  }
  /// The saved copy of an answer, if any.
  func savedValue<T: Decodable & Sendable>(_ type: T.Type, _ name: String) async -> T? { await saved.value(type, savedKey(name)) }

  /// The church and library generation a load starts with: capture it before the first await.
  var churchScope: ChurchScope { ChurchScope(church: account?.activeChurchId ?? "none", token: libraryToken) }
  /// Whether an answer fetched under `scope` may still be written (same church, same library generation).
  func holds(_ scope: ChurchScope) -> Bool { scope.holds(church: account?.activeChurchId ?? "none", token: libraryToken) }
  /// Forgets a saved answer of the church the request was made for, only while that church is still shown.
  func removeSaved(_ name: String, scope: ChurchScope) async {
    if holds(scope) { await saved.remove(scope.key(name)) }
  }
  /// Asks the server, and saves what it answers under the church the request was made for, only while that church is still shown.
  func fresh<T: Codable & Sendable>(_ name: String, scope: ChurchScope, _ fetch: () async throws -> T) async throws -> T {
    let value = try await fetch()
    if holds(scope) { await saved.save(value, for: scope.key(name)) }
    return value
  }

  /// The app came back to the screen: check what changed (the song list, the next service), or catch up after time offline.
  func refresh() async {
    if needsReconcile {
      await reconcile()
      return
    }
    guard phase == .ready, !onDevice, !loadingSongs, Date().timeIntervalSince(lastLoad) > 30 else { return }
    await loadSongs()
  }

  var activeChurch: Church? { churches.first { $0.id == account?.activeChurchId } }

  // MARK: Offline

  /// The last church request could not reach the server (or a church chosen offline waits to be told): the saved copy is on screen.
  private(set) var offline = false
  /// when the saved song list on screen was fetched (shown in the offline note once it is over a day old)
  private(set) var offlineSavedAt: Date?
  /// the church chosen while offline, which the server is told about when it can be reached
  var pendingChurch: Church? { offlineChoice.flatMap { id in churches.first { $0.id == id } } }
  /// The church the person opened offline and the server has not been told about. Observed (the offline note reads it), and kept
  /// across launches. A wish that only puts the server back where the screen is (a refused or overtaken switch) is not a choice.
  private(set) var offlineChoice: String? = OfflinePrefs.offlineChoice {
    didSet { OfflinePrefs.offlineChoice = offlineChoice }
  }
  /// churches whose song list is saved on this device (they open offline)
  private(set) var churchesWithSaved: Set<String> = []
  /// the title of the alert that shows `switchFailure`
  private(set) var switchFailureTitle = "Can't Switch"
  private var reconciling = false
  /// Whether there is something to catch up on when the network is back.
  private var needsReconcile: Bool {
    api.hasSession && phase != .starting && (offline || api.wantedChurch != nil || account == nil)
  }
  private func noteUnreachable(_ scope: ChurchScope?) async {
    offline = true
    if let scope { offlineSavedAt = await saved.savedAt(scope.key(SavedKey.songs)) }
  }
  /// A church request worked: the offline note goes.
  func noteReachable() {
    offline = false
    offlineSavedAt = nil
    offlineChoice = nil
  }
  /// A church screen (services) was told the person is no longer in the church: the same cleanup as on the songs screen.
  func noteRemoved(_ scope: ChurchScope) async {
    guard holds(scope) else { return }
    await churchRemoved(api.wantedChurch ?? scope.church)
  }
  /// Whether an answer is saved for the church the scope names (an empty saved list counts).
  func hasSaved(_ name: String, scope: ChurchScope) async -> Bool { await saved.entry(scope.key(name)) != nil }
  /// A church request failed for a reason that is not the session ending: offline-like ones show the offline note.
  func noteFailure(_ error: Error) {
    if error.isUnreachable { offline = true }
  }
  private func refreshSavedChurches() async {
    var found: Set<String> = []
    for church in churches where await saved.entry(SavedKey.songs(church: church.id)) != nil { found.insert(church.id) }
    churchesWithSaved = found
  }
  /// The network is back (or the app came back to the screen): tell the server the church chosen offline, check the session, then
  /// reload, in that order, so nothing is read or written under the wrong church.
  func reconcile() async {
    guard needsReconcile, !reconciling else { return }
    reconciling = true
    defer { reconciling = false }
    await start()
  }
  /// The server last confirmed the session less than `SessionLease.offlineChurchLimit` ago (and its own end has not passed).
  func leaseAllows() async -> Bool {
    if let lease = await saved.value(SessionLease.self, SavedKey.lease) { return lease.allowsChurches() }
    // saved by a build before the limit: the account was saved when the server last confirmed it
    // never confirmed on this device: no church data was saved, so there is nothing to lapse (the start shows this device's songs)
    guard let at = await saved.savedAt(SavedKey.account) else { return true }
    let lease = SessionLease(confirmedAt: at, expiresAt: account?.sessionExpiresAt)
    await saved.save(lease, for: SavedKey.lease)
    return lease.allowsChurches()
  }
  /// The server confirmed the session: the account and the offline limit start again.
  private func confirmed(_ found: Account) async {
    await saved.save(found, for: SavedKey.account)
    await saved.save(SessionLease.confirmed(found), for: SavedKey.lease)
  }
  /// No word from the server for too long: signed out of churches here, their saved data gone, this device's songs on screen.
  private func lapse() async {
    libraryToken.advance()
    if player.song?.isOnDevice != true { showingPlayer = false }
    await player.forgetEverything()
    _ = api.takeSession()
    await sessionEnded()
    switchFailureTitle = "Signed Out of Churches"
    switchFailure = "It's been too long without a connection. Sign in again when you're online to open your church's songs."
  }
  private var removedAt: [String: Date] = [:]
  /// The server says the person is no longer in `id`: its saved copies go, and the server's church (or the picker) shows.
  private func churchRemoved(_ id: String, name known: String? = nil, wasShown shown: Bool? = nil) async {
    // the same removal is found by several requests at once: it is handled once
    if let at = removedAt[id], Date().timeIntervalSince(at) < 5 { return }
    removedAt[id] = Date()
    let name = known ?? churches.first { $0.id == id }?.name ?? "that church"
    libraryToken.advance()
    let token = libraryToken
    if api.wantedChurch == id { api.clearWantedChurch() }
    if offlineChoice == id { offlineChoice = nil }
    let wasShown = shown ?? (!onDevice && account?.activeChurchId == id)
    if wasShown {
      player.close()
      showingPlayer = false
      songPageRequest = nil
      songs = []
      nextService = nil
    }
    // its songs' files go too, unless another church's saved list has the same song
    let theirs = Set((await saved.value([Song].self, SavedKey.songs(church: id)) ?? []).map(\.id))
    var others: Set<String> = []
    for church in churches where church.id != id {
      for song in await saved.value([Song].self, SavedKey.songs(church: church.id)) ?? [] { others.insert(song.id) }
    }
    await saved.removeChurch(id)
    for songId in theirs.subtracting(others) {
      await files.remove(songId)
      await saved.removeFiles(of: songId)
    }
    churches.removeAll { $0.id == id }
    if let fresh = try? await api.churches() { churches = fresh.filter { $0.id != id } }
    await saved.save(churches, for: SavedKey.churches)
    await refreshSavedChurches()
    switchFailureTitle = "Removed from \(name)"
    switchFailure = "You're no longer in \(name). Its saved songs were removed from this device."
    guard libraryToken.isCurrent(token) else { return }
    if let found = try? await api.account() {
      account = found
      await confirmed(found)
    } else if let current = account, current.activeChurchId == id {
      account = Account(id: current.id, name: current.name, email: current.email, activeChurchId: nil, sessionExpiresAt: current.sessionExpiresAt)
    }
    guard libraryToken.isCurrent(token), !onDevice else { return }
    if activeChurch == nil || activeChurch?.id == id {
      phase = .choosingChurch
    } else {
      phase = .ready
      await loadSongs()
    }
  }
  #if DEBUG
    /// Simulator testing: WORSHIPHUB_OFFLINE_AGE_DAYS=<n> makes the server's last confirmation n days old (once per launch).
    private static var agedOnce = false
    private func applyDebugAge() async {
      guard !Self.agedOnce, let text = ProcessInfo.processInfo.environment["WORSHIPHUB_OFFLINE_AGE_DAYS"], let days = Double(text) else { return }
      Self.agedOnce = true
      await saved.save(SessionLease(confirmedAt: Date().addingTimeInterval(-days * 86_400)), for: SavedKey.lease)
    }
  #endif

  // MARK: Start and sign-in

  func start() async {
    problem = nil
    lastLoad = Date()
    #if DEBUG
      await applyDebugAge()
    #endif
    let token = libraryToken
    // only a session this device had can end; with none (a fresh install, or after Sign Out) the app just opens signed out
    let hadSession = api.hasSession
    if api.hasSession, account == nil {
      // shown at once (also offline) while the session is checked, while the offline limit allows
      let savedAccount = await saved.value(Account.self, SavedKey.account)
      let savedChurches = await saved.value([Church].self, SavedKey.churches) ?? []
      if await leaseAllows(), libraryToken.isCurrent(token) {
        account = savedAccount
        churches = savedChurches
        if onDevice {
          phase = .ready
          await reloadDevice()
        } else if activeChurch != nil, await saved.entry(savedKey(SavedKey.songs)) != nil {
          songs = Self.sorted(await savedValue([Song].self, SavedKey.songs) ?? [])
          if libraryToken.isCurrent(token) { phase = .ready }
        }
      }
    }
    do {
      // a church chosen offline is told first: the account read next is about it
      var removed: String?
      // its name, from the saved list (the server's list no longer has it)
      var removedName: String?
      if let wanted = api.wantedChurch {
        do {
          try await api.ensureChurch()
        } catch where OfflineSwitch.wasRemoved(error) {
          removed = wanted
          removedName = churches.first { $0.id == wanted }?.name
          api.clearWantedChurch()
        } catch where error.isUnreachable {
          // the account may still answer; the church stays the local choice
        }
      }
      guard let fromServer = try await api.account() else {
        if hadSession { await sessionEnded() } else { await showSignedOut() }
        return
      }
      await confirmed(fromServer)
      let fetched = try await api.churches()
      guard libraryToken.isCurrent(token) else { return }
      // a church the server has not been told about yet stays the one on screen
      var found = fromServer
      if let wanted = api.wantedChurch {
        found = Account(id: found.id, name: found.name, email: found.email, activeChurchId: wanted, sessionExpiresAt: found.sessionExpiresAt)
        await saved.save(found, for: SavedKey.account)
      }
      let churchChanged = account?.activeChurchId != found.activeChurchId
      // the removed church's songs leave the screen before the fallback church takes its place
      let removedWasShown = removed.map { !onDevice && account?.activeChurchId == $0 }
      account = found
      // churches the list no longer has (removed while another church was open) get the same cleanup as a refused switch
      let dropped = churches.filter { old in old.id != removed && !fetched.contains { $0.id == old.id } }
      churches = fetched
      await saved.save(churches, for: SavedKey.churches)
      await refreshSavedChurches()
      for gone in dropped {
        let wasShown = !onDevice && found.activeChurchId == gone.id
        await churchRemoved(gone.id, name: gone.name, wasShown: wasShown)
      }
      if let removed {
        await churchRemoved(removed, name: removedName, wasShown: removedWasShown)
        return
      }
      if !dropped.isEmpty { return }
      guard libraryToken.isCurrent(token) else { return }
      if fellBack {
        fellBack = false
        onDevice = OfflinePrefs.onDevice
      }
      if onDevice {
        phase = .ready
        noteReachable()
        await reloadDevice()
        return
      }
      if activeChurch == nil {
        phase = .choosingChurch
      } else {
        if churchChanged {
          // the server's church changed elsewhere: its songs, not the old church's
          libraryToken.advance()
          if player.song.map({ !$0.isOnDevice }) == true {
            player.close()
            showingPlayer = false
          }
          songs = Self.sorted(await savedValue([Song].self, SavedKey.songs) ?? [])
        }
        phase = .ready
        await loadSongs()
      }
    } catch {
      guard libraryToken.isCurrent(token) else { return }
      if SessionVerdict.classify(error) == .ended {
        await sessionEnded()
        return
      }
      if !api.hasSession {
        await showSignedOut()
        return
      }
      let savedList = await saved.entry(savedKey(SavedKey.songs))
      let hasSavedChurch = activeChurch != nil && savedList != nil
      let plan = StartPlan.decide(hasSavedChurch: hasSavedChurch, leaseAllows: await leaseAllows(), outcome: .unreachable)
      guard libraryToken.isCurrent(token) else { return }
      await refreshSavedChurches()
      switch plan {
      case .lapse:
        await lapse()
      case .showSavedChurch:
        await noteUnreachable(churchScope)
        if onDevice {
          phase = .ready
          await reloadDevice()
        } else {
          phase = .ready
          // the saved list, the open song back in the dock
          await loadSongs()
        }
      default:
        // a session but nothing saved to show: this device's songs, the session kept for when the network is back
        // shown for now; not remembered as the person's choice, so the church opens again when the network is back
        offline = true
        applyingFallback = true
        onDevice = account != nil
        applyingFallback = false
        fellBack = onDevice
        phase = account != nil ? .ready : .signedOut
        await reloadDevice()
      }
    }
  }

  /// The server ended the session (not the person): signed out, church downloads gone, and the person is told.
  private func sessionEnded() async {
    await forgetSaved()
    await showSignedOut()
    switchFailureTitle = "Signed Out"
    switchFailure = "Your session ended or you were removed from your church. Sign in again to open your church's songs. Songs on This Device stay."
  }
  /// Nobody is signed in: the device's songs.
  private func showSignedOut() async {
    switchingTo = nil
    onDevice = false
    noteReachable()
    phase = .signedOut
    await reloadDevice()
  }

  func requestCode(email: String) async -> Bool {
    problem = nil
    do {
      try await api.requestCode(email: email.trimmingCharacters(in: .whitespacesAndNewlines))
      return true
    } catch {
      problem = error.actionMessage
      return false
    }
  }

  func signIn(email: String, code: String) async {
    problem = nil
    do {
      try await api.signIn(email: email.trimmingCharacters(in: .whitespacesAndNewlines), code: code)
      // a device song stays open only on the device's list
      if player.song?.isOnDevice == true { player.close() }
      libraryToken.advance()
      onDevice = false
      showingSignIn = false
      await start()
    } catch {
      problem = error.actionMessage
    }
  }

  /// the Sign Out question is open
  var confirmingSignOut = false
  /// Ends here at once, also offline; the server is told in the background (best effort).
  func signOut() async {
    libraryToken.advance()
    if player.song?.isOnDevice != true { showingPlayer = false }
    let old = api.takeSession()
    Task { [api] in await api.endOnServer(old) }
    await player.forgetEverything()
    // the person signed out: no "session ended" alert
    await forgetSaved()
    await showSignedOut()
  }

  /// Nothing of the church stays on the device.
  private func forgetSaved() async {
    preparing?.cancel()
    await saved.removeAll()
    await files.removeAll()
    OfflinePrefs.forget()
    RecentChurches.forget()
    api.clearWantedChurch()
    offlineChoice = nil
    account = nil
    churches = []
    churchesWithSaved = []
    songs = []
    nextService = nil
  }

  // MARK: Church and songs

  private let switches = ChoiceQueue()
  /// Church switches run one at a time, in the order asked. The choice is counted when it is asked for (a later choice, church or
  /// device, makes every earlier one write nothing, even one still waiting its turn).
  /// Counts a choice at the tap, before its task starts (rapid choices keep their order): pass the result to `choose`.
  func claimChoice() -> LibraryToken {
    libraryToken.advance()
    return libraryToken
  }
  func choose(_ church: Church, claimed: LibraryToken? = nil) async {
    problem = nil
    switchFailure = nil
    switchFailureTitle = "Can't Switch"
    if claimed == nil { libraryToken.advance() }
    let token = claimed ?? libraryToken
    await switches.run(captured: token, current: { self.libraryToken }) { await self.switchChurch(church, token: token) }
  }
  /// What the server must be on for the library on screen: the church shown, told before any church request.
  private func restoreWish(_ previous: String?) {
    if let previous { api.wantChurch(previous) } else { api.clearWantedChurch() }
  }
  private func switchChurch(_ church: Church, token: LibraryToken) async {
    let previous = account?.activeChurchId
    switchingTo = church.name
    defer { if switchingTo == church.name { switchingTo = nil } }
    do {
      // the choice is a wish until the server confirms it (one at a time, so a slower earlier attempt never lands after it)
      api.wantChurch(church.id)
      try await api.ensureChurch()
      // overtaken by a newer choice: it writes nothing; the library on screen is what the server is put back on
      guard libraryToken.isCurrent(token) else {
        if account?.activeChurchId != church.id { restoreWish(previous) }
        return
      }
      // the account answers before the screen leaves its library, so a failure keeps the one on screen
      let found: Account?
      do {
        found = try await api.account()
      } catch {
        // the server moved but the app can't follow: it is put back where the screen is before the next church call
        restoreWish(previous)
        throw error
      }
      guard libraryToken.isCurrent(token) else {
        if account?.activeChurchId != church.id { restoreWish(previous) }
        return
      }
      guard let found else {
        await sessionEnded()
        return
      }
      await confirmed(found)
      noteReachable()
      await show(church, account: found, token: token)
    } catch {
      guard libraryToken.isCurrent(token) else {
        restoreWish(previous)
        return
      }
      if SessionVerdict.classify(error) == .ended {
        await sessionEnded()
        return
      }
      if OfflineSwitch.wasRemoved(error) {
        restoreWish(previous)
        await churchRemoved(church.id)
        return
      }
      let hasSaved = await saved.entry(SavedKey.songs(church: church.id)) != nil
      let plan = OfflineSwitch.plan(churchName: church.name, hasSavedSongs: hasSaved, leaseAllows: await leaseAllows(), error: error)
      guard libraryToken.isCurrent(token) else {
        restoreWish(previous)
        return
      }
      switch plan {
      case .switchLocally:
        // its saved copy, now; the server is told when it can be reached
        api.wantChurch(church.id)
        guard let current = account else { return }
        offlineChoice = church.id
        let local = Account(id: current.id, name: current.name, email: current.email, activeChurchId: church.id, sessionExpiresAt: current.sessionExpiresAt)
        // the saved account is not a confirmation: the offline limit is kept apart (`lease`)
        await saved.save(local, for: SavedKey.account)
        offline = true
        await show(church, account: local, token: token)
      case .refuse(let message):
        restoreWish(previous)
        offline = true
        switchFailure = message
      case .lapse:
        await lapse()
      case .propagate:
        restoreWish(previous)
        switchFailure = error.message
      }
    }
  }
  /// Leaves the library on screen for `church` (all or nothing: called once the switch is decided).
  private func show(_ church: Church, account found: Account, token: LibraryToken) async {
    // songs belong to a church: the open one closes
    player.close()
    showingPlayer = false
    songPageRequest = nil
    onDevice = false
    songs = []
    account = found
    let cached = Self.sorted(await savedValue([Song].self, SavedKey.songs) ?? [])
    guard libraryToken.isCurrent(token) else { return }
    songs = cached
    nextService = nil
    if offline { offlineSavedAt = await saved.savedAt(savedKey(SavedKey.songs)) }
    phase = .ready
    await loadSongs()
  }
  /// why a switch to a church did not happen (shown on any library screen)
  var switchFailure: String?

  /// Pull to refresh: the song list again, or the catch-up after time offline.
  func retry() async {
    if needsReconcile { await reconcile() } else { await loadSongs() }
  }

  func loadSongs() async {
    if showingDevice {
      await reloadDevice()
      return
    }
    let token = libraryToken
    let scope = churchScope
    loadingSongs = true
    lastLoad = Date()
    defer { if libraryToken.isCurrent(token) { loadingSongs = false } }
    if songs.isEmpty {
      let cached = await savedValue([Song].self, SavedKey.songs) ?? []
      guard libraryToken.isCurrent(token) else { return }
      songs = Self.sorted(cached)
    }
    do {
      // a church chosen offline is told to the server first (the gate in the client)
      let fetched = try await fresh(SavedKey.songs, scope: scope) { try await api.songs() }
      guard libraryToken.isCurrent(token) else { return }
      songs = Self.sorted(fetched)
      problem = nil
      noteReachable()
      await refreshSavedChurches()
      // the song that was open last time comes back to the dock, not playing
      if player.song == nil, let last = PlayerModel.lastSongId, let song = songs.first(where: { $0.id == last }), song.hasStems {
        player.open(song)
      }
    } catch APIError.noActiveChurch {
      guard libraryToken.isCurrent(token) else { return }
      phase = .choosingChurch
      return
    } catch {
      guard libraryToken.isCurrent(token) else { return }
      if SessionVerdict.classify(error) == .ended {
        await sessionEnded()
        return
      }
      if OfflineSwitch.wasRemoved(error) {
        await churchRemoved(api.wantedChurch ?? scope.church)
        return
      }
      if error.isUnreachable {
        // too long without word from the server: church data goes
        if !(await leaseAllows()) {
          await lapse()
          return
        }
        await noteUnreachable(scope)
        guard libraryToken.isCurrent(token) else { return }
      }
      // offline with a saved list (even an empty one the server sent): show it, quietly
      let hasSaved = await saved.entry(scope.key(SavedKey.songs)) != nil
      guard libraryToken.isCurrent(token) else { return }
      problem = error.isUnreachable && hasSaved ? nil : error.message
      if player.song == nil, let last = PlayerModel.lastSongId, let song = songs.first(where: { $0.id == last }), song.hasStems {
        player.open(song)
      }
    }
    guard libraryToken.isCurrent(token) else { return }
    await loadNextService(scope)
  }

  // MARK: The next service, ready on the device

  private func loadNextService(_ scope: ChurchScope) async {
    if nextService == nil {
      let cached = await saved.value(Service.self, scope.key(SavedKey.next))
      guard holds(scope) else { return }
      nextService = cached
    }
    do {
      let upcoming = try await api.nextService()
      guard holds(scope) else { return }
      if let found = upcoming {
        nextService = found
        await saved.save(found, for: scope.key(SavedKey.next))
        // its page opens offline too
        await saved.save(found, for: scope.key(SavedKey.service(found.id)))
      } else {
        nextService = nil
        await saved.remove(scope.key(SavedKey.next))
      }
    } catch {}
    // the services list opens offline too
    _ = try? await fresh(SavedKey.services, scope: scope) { try await api.services() }
    await refreshPlanPermission(scope)
    guard holds(scope) else { return }
    await tidy()
    prepareNextService()
  }

  /// Songs of the next service that have stems.
  private var serviceSongs: [Song] {
    let ids = Set((nextService?.items ?? []).filter { $0.kind == .song && !$0.archived }.compactMap(\.songId))
    return songs.filter { ids.contains($0.id) && $0.hasStems }
  }

  /// Songs that stay on the device: the next service's and the open one.
  private var kept: Set<String> { Set(serviceSongs.map(\.id) + [player.song?.id].compactMap { $0 }) }

  /// Old and least played songs go (5 days unplayed, then while over 5 GB).
  func tidy() async {
    // a stem two songs share (the same song in two churches) is kept once
    await files.dedupe()
    await files.tidy(keep: kept)
  }

  /// Saves the next service's charts, analyses and manifests (small), so its songs open at once and on stage with no network. Their
  /// stems download when each song is opened.
  private func prepareNextService() {
    guard nextService != nil, preparing == nil, Connection.shared.online else { return }
    let ids = Set((nextService?.items ?? []).filter { $0.kind == .song && !$0.archived }.compactMap(\.songId))
    let songs = self.songs.filter { ids.contains($0.id) }
    let scope = churchScope
    preparing = Task { [api, saved] in
      defer { self.preparing = nil }
      let holds: @Sendable () async -> Bool = { [weak self] in await self?.holds(scope) ?? false }
      for song in songs {
        for path in ["chart.pro", "analysis.json"] + (song.hasStems ? ["stems/manifest.json"] : []) {
          guard !Task.isCancelled, await holds() else { return }
          _ = try? await saved.refreshFile(api, song.id, path, holds: holds)
        }
      }
    }
  }

  // MARK: Planning services (editors and up)
  /// Whether the person may plan services, by person and church (what the server last said; unknown is no). Only shows or hides the
  /// controls: the server decides on every write.
  private var planPermission: [String: Bool] = [:]
  private func planKey(_ church: String) -> String { "\(account?.id ?? "none")/\(church)" }
  var canPlanServices: Bool { planPermission[planKey(account?.activeChurchId ?? "none")] ?? false }
  /// Reads the saved answer, then asks the server (online); the answer is saved for the church the question was about.
  func refreshPlanPermission(_ scope: ChurchScope) async {
    guard scope.church != "none" else { return }
    let key = planKey(scope.church)
    if planPermission[key] == nil, let kept = await saved.value(Bool.self, scope.key(SavedKey.planServices)), holds(scope) { planPermission[key] = kept }
    guard let answer = try? await api.canPlanServices(), holds(scope) else { return }
    planPermission[key] = answer
    await saved.save(answer, for: scope.key(SavedKey.planServices))
  }
  /// Runs a change to a service and keeps the answer (the service, the list, the next service) under the church the change was made
  /// for, only while that church is still shown. A "no" from the server takes the edit controls away.
  func writeService(_ work: @escaping @Sendable (WorshipHub) async throws -> Service?) async throws -> ServiceWriteResult {
    let scope = churchScope
    let token = libraryToken
    do {
      // in the church switches' queue: a switch asked for before it runs first (then this is skipped, nothing is sent), one asked
      // for during it waits until it is done, so the server's active church can't change under the write
      let box = WriteOutcome()
      await switches.run(captured: token, current: { self.libraryToken }) {
        do {
          box.value = .success(try await ServiceWrite.run(self.api, saved: self.saved, scope: scope, holds: { await self.holds(scope) }, work))
        } catch {
          box.value = .failure(error)
        }
      }
      guard let outcome = box.value else { throw PlanError.churchChanged }
      let result = try outcome.get()
      if result.current {
        noteReachable()
        if result.nextKnown {
          nextService = result.next
          prepareNextService()
        }
      }
      return result
    } catch PlanError.notAllowed {
      if holds(scope) {
        planPermission[planKey(scope.church)] = false
        await saved.save(false, for: scope.key(SavedKey.planServices))
      }
      throw PlanError.notAllowed
    } catch {
      if holds(scope) { noteFailure(error) }
      throw error
    }
  }
  // MARK: One song, checked again

  /// Charts redraw when this goes up for their song.
  private(set) var chartRevision: [String: Int] = [:]
  private(set) var refreshing: Set<String> = []

  /// Asks the server again for a song's chart, analysis and stems manifest; what changed is shown at once (an open song reopens at
  /// the same place). Says what happened, in a few words.
  func refreshSong(_ song: Song) async -> String {
    refreshing.insert(song.id)
    defer { refreshing.remove(song.id) }
    let oldChart = await saved.file(song.id, "chart.pro")
    let oldManifest = await saved.file(song.id, "stems/manifest.json")
    let oldAnalysis = await saved.file(song.id, "analysis.json")
    do {
      let analysis = try await saved.refreshFile(api, song.id, "analysis.json")
      let chart = try await saved.refreshFile(api, song.id, "chart.pro")
      let manifest = song.hasStems ? try await saved.refreshFile(api, song.id, "stems/manifest.json") : oldManifest
      if chart != oldChart || analysis != oldAnalysis { chartRevision[song.id, default: 0] += 1 }
      if manifest != oldManifest, player.song?.id == song.id { player.reopen() }
      return chart != oldChart || analysis != oldAnalysis || manifest != oldManifest ? "Updated" : "Up to date"
    } catch {
      return error.actionMessage
    }
  }
}

extension AppModel {
  /// The API's address: Info.plist's WorshipHubAPIURL; in a Debug build WORSHIPHUB_API_URL may replace it (the local Worker).
  static var apiURL: URL {
    #if DEBUG
      if let given = ProcessInfo.processInfo.environment["WORSHIPHUB_API_URL"], let url = URL(string: given) { return url }
    #endif
    if let text = Bundle.main.object(forInfoDictionaryKey: "WorshipHubAPIURL") as? String, let url = URL(string: text) { return url }
    return WorshipHub.production
  }

  /// The session token's home. A Debug build may start with WORSHIPHUB_TOKEN (from the local Worker's dev sign-in).
  static var tokens: any TokenStore {
    let keychain = KeychainTokenStore()
    // The Keychain outlives the app: after deleting and installing it again, start signed out
    let launched = "launchedBefore"
    if !UserDefaults.standard.bool(forKey: launched) {
      keychain.save(nil)
      UserDefaults.standard.set(true, forKey: launched)
    }
    #if DEBUG
      if let given = ProcessInfo.processInfo.environment["WORSHIPHUB_TOKEN"], !given.isEmpty { keychain.save(given) }
    #endif
    return keychain
  }
}

/// The answer of a service write made inside the switch queue.
@MainActor private final class WriteOutcome {
  var value: Result<ServiceWriteResult, Error>?
}
