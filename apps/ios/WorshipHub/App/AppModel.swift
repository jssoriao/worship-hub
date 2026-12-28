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

  let api: WorshipHub
  /// the open song, playing on every screen
  let player: PlayerModel

  init(api: WorshipHub) {
    self.api = api
    player = PlayerModel(api: api)
  }

  var activeChurch: Church? { churches.first { $0.id == account?.activeChurchId } }

  // MARK: Start and sign-in

  func start() async {
    problem = nil
    do {
      guard let found = try await api.account() else {
        phase = .signedOut
        return
      }
      account = found
      churches = try await api.churches()
      if activeChurch == nil {
        phase = .choosingChurch
      } else {
        phase = .ready
        await loadSongs()
      }
    } catch APIError.signedOut {
      phase = .signedOut
    } catch {
      // offline at launch with a stored session: show the library, which says what is wrong
      problem = error.localizedDescription
      phase = api.hasSession ? .ready : .signedOut
    }
  }

  func requestCode(email: String) async -> Bool {
    problem = nil
    do {
      try await api.requestCode(email: email.trimmingCharacters(in: .whitespacesAndNewlines))
      return true
    } catch {
      problem = error.localizedDescription
      return false
    }
  }

  func signIn(email: String, code: String) async {
    problem = nil
    do {
      try await api.signIn(email: email.trimmingCharacters(in: .whitespacesAndNewlines), code: code)
      await start()
    } catch {
      problem = error.localizedDescription
    }
  }

  func signOut() async {
    showingPlayer = false
    await player.forgetEverything()
    await api.signOut()
    account = nil
    churches = []
    songs = []
    phase = .signedOut
  }

  // MARK: Church and songs

  func choose(_ church: Church) async {
    problem = nil
    do {
      try await api.setActiveChurch(church.id)
      // songs belong to a church: the open one closes
      player.close()
      showingPlayer = false
      account = try await api.account()
      songs = []
      phase = .ready
      await loadSongs()
    } catch APIError.signedOut {
      phase = .signedOut
    } catch {
      problem = error.localizedDescription
    }
  }

  func loadSongs() async {
    loadingSongs = true
    defer { loadingSongs = false }
    do {
      songs = try await api.songs()
      problem = nil
      // the song that was open last time comes back to the dock, not playing
      if player.song == nil, let last = PlayerModel.lastSongId, let song = songs.first(where: { $0.id == last }), song.hasStems {
        player.open(song)
      }
    } catch APIError.signedOut {
      await signOut()
    } catch APIError.noActiveChurch {
      phase = .choosingChurch
    } catch {
      problem = error.localizedDescription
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
