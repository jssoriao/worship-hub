import Foundation
import Observation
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

  /// Shows the device's songs (and closes a church's open song).
  func openDevice() async {
    if player.song.map({ !$0.isOnDevice }) == true {
      player.close()
      showingPlayer = false
    }
    if isSignedIn { onDevice = true }
    await reloadDevice()
  }

  private func reloadDevice() async {
    songs = await device.list().map(\.song)
    // the song that was open last time comes back to the dock, not playing
    if player.song == nil, let last = PlayerModel.lastSongId, let song = songs.first(where: { $0.id == last }) { player.open(song) }
  }

  /// Imports stems as one song of this device: a folder (its subfolders are groups) or audio files.
  func importSong(_ urls: [URL], title: String) async {
    problem = nil
    let scoped = urls.map { ($0, $0.startAccessingSecurityScopedResource()) }
    defer { for (url, ok) in scoped where ok { url.stopAccessingSecurityScopedResource() } }
    do {
      let isFolder = urls.count == 1 && (try? urls[0].resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true
      _ = isFolder ? try await device.importFolder(urls[0], title: title) : try await device.importFiles(urls, title: title)
      await reloadDevice()
    } catch {
      problem = error.localizedDescription
    }
  }

  func removeDeviceSong(_ song: Song) async {
    if player.song?.id == song.id { player.dismiss() }
    await device.remove(song.id)
    await reloadDevice()
  }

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
    for song in await device.list().map(\.song) { titles[song.id] = song.title }
    for song in songs { titles[song.id] = song.title }
    return titles
  }
  /// The saved copy of an answer, if any.
  func savedValue<T: Decodable & Sendable>(_ type: T.Type, _ name: String) async -> T? { await saved.value(type, savedKey(name)) }

  /// Asks the server, and saves what it answers.
  func fresh<T: Codable & Sendable>(_ name: String, _ fetch: () async throws -> T) async throws -> T {
    let value = try await fetch()
    await saved.save(value, for: savedKey(name))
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
    if api.hasSession, account == nil {
      // shown at once (also offline) while the session is checked
      account = await saved.value(Account.self, "account")
      churches = await saved.value([Church].self, "churches") ?? []
      if activeChurch != nil {
        songs = await savedValue([Song].self, "songs") ?? []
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
      await saved.save(found, for: "account")
      churches = try await api.churches()
      await saved.save(churches, for: "churches")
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
      onDevice = false
      showingSignIn = false
      await start()
    } catch {
      problem = error.message
    }
  }

  func signOut() async {
    showingPlayer = false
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
  }

  // MARK: Church and songs

  func choose(_ church: Church) async {
    problem = nil
    do {
      try await api.setActiveChurch(church.id)
      // songs belong to a church: the open one closes
      player.close()
      showingPlayer = false
      onDevice = false
      account = try await api.account()
      if let account { await saved.save(account, for: "account") }
      songs = await savedValue([Song].self, "songs") ?? []
      nextService = nil
      phase = .ready
      await loadSongs()
    } catch APIError.signedOut {
      await showSignedOut()
    } catch {
      problem = error.message
    }
  }

  func loadSongs() async {
    if showingDevice {
      await reloadDevice()
      return
    }
    loadingSongs = true
    lastLoad = Date()
    defer { loadingSongs = false }
    if songs.isEmpty { songs = await savedValue([Song].self, "songs") ?? [] }
    do {
      songs = try await fresh("songs") { try await api.songs() }
      problem = nil
      // the song that was open last time comes back to the dock, not playing
      if player.song == nil, let last = PlayerModel.lastSongId, let song = songs.first(where: { $0.id == last }), song.hasStems {
        player.open(song)
      }
    } catch APIError.signedOut {
      await signOut()
      return
    } catch APIError.noActiveChurch {
      phase = .choosingChurch
      return
    } catch {
      // offline with a saved list: show it, quietly
      problem = error.isOffline && !songs.isEmpty ? nil : error.message
      if player.song == nil, let last = PlayerModel.lastSongId, let song = songs.first(where: { $0.id == last }), song.hasStems {
        player.open(song)
      }
    }
    await loadNextService()
  }

  // MARK: The next service, ready on the device

  private func loadNextService() async {
    if nextService == nil { nextService = await savedValue(Service.self, "next") }
    do {
      if let found = try await api.nextService() {
        nextService = found
        await saved.save(found, for: savedKey("next"))
        // its page opens offline too
        await saved.save(found, for: savedKey("service/\(found.id)"))
      } else {
        nextService = nil
        await saved.remove(savedKey("next"))
      }
    } catch {}
    // the services list opens offline too
    _ = try? await fresh("services") { try await api.services() }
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
