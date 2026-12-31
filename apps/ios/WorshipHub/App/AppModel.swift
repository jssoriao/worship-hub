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
  private(set) var onDevice = false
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
  }

  // MARK: This device's songs
  /// Which library's answers may still be written: advanced on every switch (device, church, sign-in, sign-out). Every loader
  /// captures it before its first await and writes only if it is still current.
  private(set) var libraryToken = LibraryToken()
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
      Task { await perform(request) }
    }
  }
  /// Takes the request in the button's own action (before the dialog's dismissal can clear it), then switches.
  func confirmSwitch() {
    guard let request = switchRequest else { return }
    switchRequest = nil
    Task { await perform(request) }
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
  private func perform(_ request: SwitchRequest) async {
    switch request {
    case .device: await openDevice()
    case .church(let church):
      if church.id == activeChurch?.id, !serverOutOfStep {
        // the church already on the account: its saved copy shows at once, with or without signal
        if onDevice { await showSavedChurch() }
      } else {
        await choose(church)
      }
    case .signIn:
      if !isSignedIn { showingSignIn = true }
    case .openIn: await openDevice()
    }
    if request == .openIn { await startPendingImport() }
  }
  /// Shows the device's songs (and closes a church's open song).
  func openDevice() async {
    libraryToken.advance()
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
  /// Leaves the device library for the active church, from its saved list; the list refreshes when there is signal.
  private func showSavedChurch() async {
    libraryToken.advance()
    let token = libraryToken
    if player.song?.isOnDevice == true {
      player.close()
      showingPlayer = false
    }
    songPageRequest = nil
    onDevice = false
    nextService = nil
    problem = nil
    let cached = Self.sorted(await savedValue([Song].self, "songs") ?? [])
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
    /// Simulator testing: import a zip or folder into the device library without the picker.
    func debugImport(_ url: URL, title: String) async {
      if phase == .starting { try? await Task.sleep(for: .seconds(1)) }
      await openDevice()
      await scanImport([url], zip: url.pathExtension.lowercased() == "zip")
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
      Task { await startPendingImport() }
    }
  }
  func startPendingImport() async {
    guard let decision = pendingImport else { return }
    pendingImport = nil
    if !showingDevice { await openDevice() }
    await scanImport([decision.source], zip: true, cleanup: decision.cleanup)
  }
  // MARK: Changing device songs
  private func deviceChanged(_ id: String) async {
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
    for church in churches {
      for song in await saved.value([Song].self, "\(church.id)/songs") ?? [] { titles[song.id] = song.title }
    }
    // this device's readable songs (a folder that can't be opened has no title)
    for case .song(let song) in await device.list() { titles[song.id] = song.title }
    for song in songs { titles[song.id] = song.title }
    return titles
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

  /// The app came back to the screen: check what changed (the song list, the next service).
  func refresh() async {
    guard phase == .ready, !onDevice, !loadingSongs, Date().timeIntervalSince(lastLoad) > 30 else { return }
    await loadSongs()
  }

  var activeChurch: Church? { churches.first { $0.id == account?.activeChurchId } }

  // MARK: Start and sign-in

  func start() async {
    problem = nil
    lastLoad = Date()
    let token = libraryToken
    if api.hasSession, account == nil {
      // shown at once (also offline) while the session is checked
      account = await saved.value(Account.self, "account")
      churches = await saved.value([Church].self, "churches") ?? []
      if activeChurch != nil, libraryToken.isCurrent(token) {
        songs = Self.sorted(await savedValue([Song].self, "songs") ?? [])
        phase = .ready
      }
    }
    do {
      guard let found = try await api.account() else {
        await forgetSaved()
        await showSignedOut()
        return
      }
      account = found
      serverChurchId = nil
      await saved.save(found, for: "account")
      churches = try await api.churches()
      await saved.save(churches, for: "churches")
      guard libraryToken.isCurrent(token) else { return }
      if activeChurch == nil {
        phase = .choosingChurch
      } else {
        phase = .ready
        await loadSongs()
      }
    } catch APIError.signedOut {
      await forgetSaved()
      await showSignedOut()
    } catch {
      if error.isOffline, phase == .ready {
        // the saved list, the open song back in the dock
        await loadSongs()
        return
      }
      // offline at launch with a stored session: show the library, which says what is wrong
      problem = error.message
      if api.hasSession { phase = .ready } else { await showSignedOut() }
    }
  }

  /// Nobody is signed in: the device's songs.
  private func showSignedOut() async {
    onDevice = false
    phase = .signedOut
    await reloadDevice()
  }

  func requestCode(email: String) async -> Bool {
    problem = nil
    do {
      try await api.requestCode(email: email.trimmingCharacters(in: .whitespacesAndNewlines))
      return true
    } catch {
      problem = error.message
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
      problem = error.message
    }
  }

  func signOut() async {
    libraryToken.advance()
    if player.song?.isOnDevice != true { showingPlayer = false }
    await player.forgetEverything()
    await api.signOut()
    await forgetSaved()
    await showSignedOut()
  }

  /// Nothing of the church stays on the device.
  private func forgetSaved() async {
    preparing?.cancel()
    await saved.removeAll()
    await files.removeAll()
    OfflinePrefs.forget()
    account = nil
    churches = []
    songs = []
    nextService = nil
    serverChurchId = nil
  }

  // MARK: Church and songs

  private let switches = ChoiceQueue()
  /// The church the server believes is active, when the app could not confirm it matches the account on screen (a switch that
  /// was overtaken after the server moved, or whose rollback failed). nil: they agree.
  private var serverChurchId: String?
  /// the server is on another church than the account on screen: church calls must first put it back
  private var serverOutOfStep: Bool { serverChurchId != nil && serverChurchId != account?.activeChurchId }
  /// Church switches run one at a time, in the order asked. The choice is counted when it is asked for (a later choice, church or
  /// device, makes every earlier one write nothing, even one still waiting its turn).
  func choose(_ church: Church) async {
    problem = nil
    switchFailure = nil
    libraryToken.advance()
    let token = libraryToken
    await switches.run(captured: token, current: { self.libraryToken }) { await self.switchChurch(church, token: token) }
  }
  private func switchChurch(_ church: Church, token: LibraryToken) async {
    let previous = account?.activeChurchId
    do {
      try await api.setActiveChurch(church.id)
      serverChurchId = church.id
      // overtaken by a newer choice: it writes nothing, and the next church call puts the server back in step
      guard libraryToken.isCurrent(token) else { return }
      // the account answers before the screen leaves its library, so a failure keeps the one on screen
      let found: Account?
      do {
        found = try await api.account()
      } catch {
        // the server moved but the app can't follow: put the server back where the screen is
        if let previous, (try? await api.setActiveChurch(previous)) != nil { serverChurchId = nil }
        throw error
      }
      guard libraryToken.isCurrent(token) else { return }
      guard let found else {
        await forgetSaved()
        await showSignedOut()
        return
      }
      // songs belong to a church: the open one closes
      player.close()
      showingPlayer = false
      songPageRequest = nil
      onDevice = false
      songs = []
      account = found
      serverChurchId = nil
      await saved.save(found, for: "account")
      let cached = Self.sorted(await savedValue([Song].self, "songs") ?? [])
      guard libraryToken.isCurrent(token) else { return }
      songs = cached
      nextService = nil
      phase = .ready
      await loadSongs()
    } catch APIError.signedOut {
      guard libraryToken.isCurrent(token) else { return }
      await showSignedOut()
    } catch {
      guard libraryToken.isCurrent(token) else { return }
      problem = error.message
      switchFailure = error.isOffline ? "Can't reach the church without a connection. Try again when you're online." : error.message
    }
  }
  /// why a switch to a church did not happen (shown on any library screen)
  var switchFailure: String?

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
      let cached = await savedValue([Song].self, "songs") ?? []
      guard libraryToken.isCurrent(token) else { return }
      songs = Self.sorted(cached)
    }
    do {
      if serverOutOfStep, let id = account?.activeChurchId {
        try await api.setActiveChurch(id)
        serverChurchId = nil
      }
      let fetched = try await fresh("songs", scope: scope) { try await api.songs() }
      guard libraryToken.isCurrent(token) else { return }
      songs = Self.sorted(fetched)
      problem = nil
      // the song that was open last time comes back to the dock, not playing
      if player.song == nil, let last = PlayerModel.lastSongId, let song = songs.first(where: { $0.id == last }), song.hasStems {
        player.open(song)
      }
    } catch APIError.signedOut {
      guard libraryToken.isCurrent(token) else { return }
      await signOut()
      return
    } catch APIError.noActiveChurch {
      guard libraryToken.isCurrent(token) else { return }
      phase = .choosingChurch
      return
    } catch {
      guard libraryToken.isCurrent(token) else { return }
      // offline with a saved list: show it, quietly
      problem = error.isOffline && !songs.isEmpty ? nil : error.message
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
      let cached = await saved.value(Service.self, scope.key("next"))
      guard holds(scope) else { return }
      nextService = cached
    }
    do {
      let upcoming = try await api.nextService()
      guard holds(scope) else { return }
      if let found = upcoming {
        nextService = found
        await saved.save(found, for: scope.key("next"))
        // its page opens offline too
        await saved.save(found, for: scope.key("service/\(found.id)"))
      } else {
        nextService = nil
        await saved.remove(scope.key("next"))
      }
    } catch {}
    // the services list opens offline too
    _ = try? await fresh("services", scope: scope) { try await api.services() }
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

  /// Old and least played songs go (5 days unplayed, then while over 1 GB).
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
    preparing = Task { [api, saved] in
      defer { self.preparing = nil }
      for song in songs {
        guard !Task.isCancelled else { return }
        _ = try? await saved.refreshFile(api, song.id, "chart.pro")
        _ = try? await saved.refreshFile(api, song.id, "analysis.json")
        if song.hasStems { _ = try? await saved.refreshFile(api, song.id, "stems/manifest.json") }
      }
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
      return error.message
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
