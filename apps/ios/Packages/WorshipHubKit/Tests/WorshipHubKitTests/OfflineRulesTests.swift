import Foundation
import HTTPTypes
import OpenAPIRuntime
import Synchronization
import Testing
@testable import WorshipHubKit
private let base = URL(string: "https://x.test")!
/// A network that fails the way the real one does.
final class DownTransport: ClientTransport {
  let error: Error
  private let seen = Mutex<[HTTPRequest]>([])
  var requests: [HTTPRequest] { seen.withLock { $0 } }
  init(_ error: Error = URLError(.notConnectedToInternet)) { self.error = error }
  func send(_ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String) async throws -> (HTTPResponse, HTTPBody?) {
    seen.withLock { $0.append(request) }
    throw error
  }
}
private func hub(_ token: String? = "t", pending: String? = nil, _ respond: @escaping @Sendable (HTTPRequest) -> FakeServer.Answer) -> (WorshipHub, FakeServer, MemoryTokenStore, MemoryPendingStore) {
  let server = FakeServer(respond)
  let tokens = MemoryTokenStore(token)
  let store = MemoryPendingStore(pending)
  return (WorshipHub(baseURL: base, tokens: tokens, transport: server, fetchFile: { try await server.fetch($0) }, pending: store), server, tokens, store)
}
private let sessionJSON = """
  {"session":{"id":"s","expiresAt":"2027-01-26T16:58:10.288Z","token":"raw","createdAt":"2026-12-27T16:58:10.289Z","updatedAt":"2026-12-27T16:58:10.289Z","userId":"u","ipAddress":null,"userAgent":null,"activeOrganizationId":"org_a"},
   "user":{"id":"u","name":"N","email":"n@example.com","emailVerified":true,"image":null,"createdAt":"2026-12-27T16:58:10.289Z","updatedAt":"2026-12-27T16:58:10.289Z","platformAdmin":false}}
  """
private let setActiveJSON = #"{"id":"org_b","name":"B","slug":"b","logo":null,"createdAt":"2026-12-27T16:58:10.232Z","metadata":null}"#
private let html = ["Content-Type": "text/html"]
@Suite struct SessionVerdictTests {
  @Test func aJSON401EndsTheSessionAndForgetsTheToken() async throws {
    let (api, _, tokens, _) = hub { _ in (401, #"{"error":"unauthorized"}"#, [:]) }
    await #expect(throws: APIError.signedOut) { try await api.songs() }
    #expect(tokens.read() == nil)
  }
  @Test func aJSON401OnTheSessionCheckSignsOut() async throws {
    let (api, _, tokens, _) = hub { _ in (401, #"{"error":"unauthorized"}"#, [:]) }
    #expect(try await api.account() == nil)
    #expect(tokens.read() == nil)
  }
  @Test func aPageThatIsNotOursNeverSignsOut() async throws {
    let (api, _, tokens, _) = hub { _ in (401, "<html>Log in to the Wi-Fi</html>", html) }
    for call in [{ _ = try await api.account() }, { _ = try await api.songs() }, { _ = try await api.churches() }, { _ = try await api.services() }] as [@Sendable () async throws -> Void] {
      do { try await call(); Issue.record("should throw") } catch {
        #expect(error.apiError != .signedOut)
        #expect(error.isUnreachable)
      }
    }
    await #expect(throws: APIError.unavailable) { try await api.songFile("song_a", "chart.pro") }
    #expect(tokens.read() == "t")
  }
  @Test func aFileJSON401SignsOut() async throws {
    let (api, _, tokens, _) = hub { _ in (401, #"{"error":"unauthorized"}"#, [:]) }
    await #expect(throws: APIError.signedOut) { try await api.songFile("song_a", "chart.pro") }
    #expect(tokens.read() == nil)
  }
  @Test(arguments: [500, 502, 503, 429, 418]) func serverTroubleKeepsTheSession(status: Int) async throws {
    let (api, _, tokens, _) = hub { _ in (status, #"{"error":"x"}"#, [:]) }
    do { _ = try await api.account(); Issue.record("should throw") } catch { #expect(error.apiError != .signedOut) }
    #expect(tokens.read() == "t")
  }
  @Test func garbageAnswersKeepTheSession() async throws {
    for answer in [(200, "<html>portal</html>", html), (200, "", [:]), (200, "{not json", [:]), (200, #"{"wrong":1}"#, [:])] as [FakeServer.Answer] {
      let (api, _, tokens, _) = hub { _ in answer }
      do { _ = try await api.account(); Issue.record("should throw") } catch {
        #expect(error.isUnreachable)
        #expect(SessionVerdict.classify(error) != .ended)
      }
      #expect(tokens.read() == "t")
    }
  }
  @Test(arguments: [URLError.timedOut, .notConnectedToInternet, .dnsLookupFailed, .networkConnectionLost, .cannotConnectToHost, .secureConnectionFailed, .cannotFindHost])
  func networkFailuresAreOfflineNotSignedOut(code: URLError.Code) async throws {
    let down = DownTransport(URLError(code))
    let tokens = MemoryTokenStore("t")
    let api = WorshipHub(baseURL: base, tokens: tokens, transport: down, fetchFile: { _ in throw URLError(code) }, pending: MemoryPendingStore())
    do { _ = try await api.account(); Issue.record("should throw") } catch {
      #expect(SessionVerdict.classify(error) == .offline)
      #expect(error.isUnreachable)
    }
    do { _ = try await api.songFile("song_a", "chart.pro"); Issue.record("should throw") } catch { #expect(error.isUnreachable) }
    #expect(tokens.read() == "t")
  }
  @Test func theSessionAnsweringNullIsSignedOut() async throws {
    let (api, _, tokens, _) = hub { _ in (200, "null", [:]) }
    #expect(try await api.account() == nil)
    #expect(tokens.read() == nil)
  }
  @Test func classifyByStatus() {
    #expect(SessionVerdict.classify(status: 401, ourJSON: true) == .ended)
    #expect(SessionVerdict.classify(status: 401, ourJSON: false) == .unavailable)
    #expect(SessionVerdict.classify(status: 503, ourJSON: true) == .unavailable)
  }
}
@Suite struct ServerChurchTests {
  private func answer(_ request: HTTPRequest) -> FakeServer.Answer {
    switch request.path ?? "" {
    case "/api/auth/organization/set-active": (200, setActiveJSON, ["set-auth-token": "renewed"])
    case "/api/auth/get-session": (200, sessionJSON, [:])
    default: (200, "[]", [:])
    }
  }
  private func paths(_ server: FakeServer) -> [String] { server.requests.map { ($0.path ?? "") } }
  @Test func churchRequestsWaitForTheServerToBeToldFirst() async throws {
    let (api, server, tokens, store) = hub(pending: "org_b", answer)
    _ = try await api.songs()
    let seen = paths(server)
    #expect(seen.first == "/api/auth/organization/set-active")
    #expect(seen.count == 2 && seen[1].contains("songs"))
    #expect(store.read() == nil)
    // the renewed token replaced the stored one and the held request carries it
    #expect(tokens.read() == "renewed")
    #expect(server.requests.last?.headerFields[.authorization] == "Bearer renewed")
    // nothing more is sent next time
    _ = try await api.songs()
    #expect(paths(server).filter { $0.contains("set-active") }.count == 1)
  }
  @Test func withNoNetworkNoChurchRequestIsSent() async throws {
    let down = DownTransport()
    let store = MemoryPendingStore("org_b")
    let api = WorshipHub(baseURL: base, tokens: MemoryTokenStore("t"), transport: down, fetchFile: { _ in throw URLError(.notConnectedToInternet) }, pending: store)
    for call in [{ _ = try await api.songs() }, { _ = try await api.services() }, { _ = try await api.nextService() }, { _ = try await api.songFile("song_a", "chart.pro") }, { try await api.ensureChurch() }] as [@Sendable () async throws -> Void] {
      do { try await call(); Issue.record("should throw") } catch {
        #expect(error.apiError == .churchNotSynced)
        #expect(error.isUnreachable)
      }
    }
    // only the set-active attempts went out; never a church request
    #expect(down.requests.allSatisfy { ($0.path ?? "").contains("set-active") })
    #expect(store.read() == "org_b")
  }
  @Test func fileRequestsAreGatedToo() async throws {
    let (api, server, _, _) = hub(pending: "org_b", answer)
    _ = try await api.songFile("song_a", "chart.pro")
    #expect(paths(server).first == "/api/auth/organization/set-active")
  }
  @Test func fiveCallsShareOneSetActive() async throws {
    let (api, server, _, _) = hub(pending: "org_b", answer)
    try await withThrowingTaskGroup(of: Void.self) { group in
      for _ in 0..<5 { group.addTask { _ = try await api.songs() } }
      try await group.waitForAll()
    }
    #expect(paths(server).filter { $0.contains("set-active") }.count == 1)
    #expect(paths(server).count == 6)
  }
  @Test func removedFromTheChurchStopsTheRequestAndKeepsTheWish() async throws {
    let (api, server, _, store) = hub(pending: "org_b") { request in
      (request.path ?? "").contains("set-active") ? (403, #"{"message":"not a member"}"#, [:]) : (200, "[]", [:])
    }
    do { _ = try await api.songs(); Issue.record("should throw") } catch {
      #expect(error.apiError == .notInChurch)
      #expect(OfflineSwitch.wasRemoved(error))
    }
    #expect(paths(server).allSatisfy { $0.contains("set-active") })
    #expect(store.read() == "org_b")
    do { try await api.ensureChurch(); Issue.record("should throw") } catch { #expect(error.apiError == .notInChurch) }
  }
  @Test func theRemovalNamesTheChurchThatFailedNotTheOneWantedFirst() async throws {
    // B is being activated; the person chooses C meanwhile; B is told, then C is refused: C is the one removed
    let calls = Mutex(0)
    let storeBox = Mutex<(any PendingChurchStore)?>(nil)
    let (api, _, _, store) = hub(pending: "org_b") { request in
      guard (request.path ?? "").contains("set-active") else { return (200, "[]", [:]) }
      let n = calls.withLock { $0 += 1; return $0 }
      if n == 1 { storeBox.withLock { $0 }?.write("org_c"); return (200, setActiveJSON, [:]) }
      return (403, #"{"message":"not a member"}"#, [:])
    }
    storeBox.withLock { $0 = store }
    let told = Mutex<[String]>([])
    api.onChurchRemoved { id in told.withLock { $0.append(id) } }
    do { _ = try await api.songs(); Issue.record("should throw") } catch { #expect(error.apiError == .notInChurch) }
    #expect(told.withLock { $0 } == ["org_c"])
    told.withLock { $0 = [] }
    do { try await api.ensureChurch(reportRemoval: true); Issue.record("should throw") } catch { #expect(error.apiError == .notInChurch) }
    #expect(told.withLock { $0 } == ["org_c"])
  }
  @Test(arguments: ["songs", "services", "service", "file", "nextService"])
  func theFirstRequestOfAnyLoaderTellsTheRemoval(loader: String) async throws {
    let (api, _, _, store) = hub(pending: "org_b") { request in
      (request.path ?? "").contains("set-active") ? (403, #"{"message":"not a member"}"#, [:]) : (200, "[]", [:])
    }
    let told = Mutex<[String]>([])
    api.onChurchRemoved { id in told.withLock { $0.append(id) } }
    do {
      switch loader {
      case "songs": _ = try await api.songs()
      case "services": _ = try await api.services()
      case "service": _ = try await api.service("svc_a")
      case "file": _ = try await api.songFile("song_a", "chart.pro")
      default: _ = try await api.nextService()
      }
      Issue.record("should throw")
    } catch { #expect(OfflineSwitch.wasRemoved(error)) }
    #expect(told.withLock { $0 } == ["org_b"])
    #expect(store.read() == "org_b")
  }
  @Test func aNetworkThatNeverAnswersTimesOutInsteadOfWaiting() async throws {
    let started = Date()
    do {
      _ = try await WorshipHub.within(0.2) { () async throws -> Int in
        try await Task.sleep(for: .seconds(30))
        return 1
      }
      Issue.record("should throw")
    } catch { #expect(error.isUnreachable) }
    #expect(Date().timeIntervalSince(started) < 5)
    #expect(try await WorshipHub.within(5) { 7 } == 7)
    #expect(WorshipHub.networkWait <= 10)
  }
  @Test func accountCallsAreNotGated() async throws {
    let (api, server, _, _) = hub(pending: "org_b", answer)
    _ = try await api.account()
    _ = try await api.churches()
    #expect(paths(server).allSatisfy { !$0.contains("set-active") })
  }
  @Test func aSessionThatEndsDuringTheCatchUpSignsOut() async throws {
    let (api, _, tokens, store) = hub(pending: "org_b") { _ in (401, #"{"error":"unauthorized"}"#, [:]) }
    await #expect(throws: APIError.signedOut) { _ = try await api.songs() }
    #expect(tokens.read() == nil)
    #expect(store.read() == nil)
  }
  @Test func signingOutForgetsTheWish() async throws {
    let (api, server, tokens, store) = hub(pending: "org_b", answer)
    await api.signOut()
    #expect(store.read() == nil && tokens.read() == nil)
    // the server is told with the old token, sent explicitly
    #expect(server.requests.last?.path == "/api/auth/sign-out")
    #expect(server.requests.last?.headerFields[.authorization] == "Bearer t")
  }
  @Test func signingOutOfflineEndsHereAtOnce() async throws {
    let tokens = MemoryTokenStore("t")
    let api = WorshipHub(baseURL: base, tokens: tokens, transport: DownTransport(), fetchFile: { _ in throw URLError(.notConnectedToInternet) }, pending: MemoryPendingStore("org_b"))
    let old = api.takeSession()
    #expect(old == "t" && tokens.read() == nil && api.wantedChurch == nil)
    // a new sign-in made meanwhile is not undone by the late server call
    tokens.save("new")
    await api.endOnServer(old)
    #expect(tokens.read() == "new")
  }
}
@Suite struct ReconcileTests {
  @Test func onlyTheLastChoiceIsWanted() async throws {
    let store = MemoryPendingStore()
    let server = ServerChurch(store: store)
    server.want("org_b")
    server.want("org_c")
    let told = Mutex<[String]>([])
    try await server.ensure { id in told.withLock { $0.append(id) } }
    #expect(told.withLock { $0 } == ["org_c"])
    #expect(server.wanted == nil)
  }
  @Test func aChoiceMadeWhileTellingIsToldNext() async throws {
    let store = MemoryPendingStore("org_b")
    let server = ServerChurch(store: store)
    let told = Mutex<[String]>([])
    try await server.ensure { id in
      told.withLock { $0.append(id) }
      if id == "org_b" { store.write("org_c") }
    }
    #expect(told.withLock { $0 } == ["org_b", "org_c"])
    #expect(server.wanted == nil)
  }
  @Test func aFailedAttemptKeepsTheWish() async throws {
    let server = ServerChurch(store: MemoryPendingStore("org_b"))
    await #expect(throws: APIError.churchNotSynced) { try await server.ensure { _ in throw APIError.churchNotSynced } }
    #expect(server.wanted == "org_b")
  }
  @Test func removalDropsOnlyThatChurchsSavedAnswers() async throws {
    let saved = SavedStore(root: FileManager.default.temporaryDirectory.appendingPathComponent("wh-\(UUID().uuidString)"))
    await saved.save([Song(id: "song_a", title: "A")], for: SavedKey.songs(church: "org_a"))
    await saved.save([Song(id: "song_b", title: "B")], for: SavedKey.songs(church: "org_b"))
    await saved.save(Data("x".utf8), for: "org_b/services")
    await saved.removeChurch("org_b")
    let gone = [await saved.entry("org_b/songs"), await saved.entry("org_b/services")]
    #expect(gone.allSatisfy { $0 == nil })
    #expect(await saved.entry("org_a/songs") != nil)
  }
}
@Suite struct OfflineSwitchTests {
  @Test func savedChurchSwitchesLocally() {
    #expect(OfflineSwitch.plan(churchName: "B", hasSavedSongs: true, leaseAllows: true, error: URLError(.notConnectedToInternet)) == .switchLocally)
    #expect(OfflineSwitch.plan(churchName: "B", hasSavedSongs: true, leaseAllows: true, error: APIError.unexpected(status: 503)) == .switchLocally)
  }
  @Test func nothingSavedRefuses() {
    #expect(OfflineSwitch.plan(churchName: "B", hasSavedSongs: false, leaseAllows: true, error: URLError(.timedOut)) == .refuse("Nothing saved for B yet. Connect once to open it."))
  }
  @Test func otherErrorsAreNotOffline() {
    #expect(OfflineSwitch.plan(churchName: "B", hasSavedSongs: true, leaseAllows: true, error: APIError.signedOut) == .propagate)
    #expect(OfflineSwitch.plan(churchName: "B", hasSavedSongs: true, leaseAllows: true, error: APIError.notInChurch) == .propagate)
  }
  @Test func aLapsedLeaseNeverSwitches() {
    #expect(OfflineSwitch.plan(churchName: "B", hasSavedSongs: true, leaseAllows: false, error: URLError(.timedOut)) == .lapse)
  }
}
@Suite struct OfflineStartTests {
  @Test func plans() {
    typealias P = StartPlan
    #expect(P.decide(hasSavedChurch: true, leaseAllows: true, outcome: .unreachable) == .showSavedChurch)
    #expect(P.decide(hasSavedChurch: false, leaseAllows: true, outcome: .unreachable) == .showDevice)
    #expect(P.decide(hasSavedChurch: true, leaseAllows: false, outcome: .unreachable) == .lapse)
    #expect(P.decide(hasSavedChurch: true, leaseAllows: false, outcome: .ended) == .signOut)
    #expect(P.decide(hasSavedChurch: false, leaseAllows: false, outcome: .confirmed(hasChurch: true)) == .showChurch)
    #expect(P.decide(hasSavedChurch: false, leaseAllows: true, outcome: .confirmed(hasChurch: false)) == .picker)
  }
}
@Suite struct SessionLeaseTests {
  private let day: TimeInterval = 86_400
  private let t0 = Date(timeIntervalSince1970: 1_800_000_000)
  @Test func theLimitIsFourteenDays() { #expect(SessionLease.offlineChurchLimit == 14 * day) }
  @Test func insideTheLimit() {
    let lease = SessionLease(confirmedAt: t0, expiresAt: t0.addingTimeInterval(30 * day))
    #expect(lease.allowsChurches(now: t0))
    #expect(lease.allowsChurches(now: t0.addingTimeInterval(13 * day)))
  }
  @Test func pastTheLimit() {
    let lease = SessionLease(confirmedAt: t0, expiresAt: nil)
    #expect(!lease.allowsChurches(now: t0.addingTimeInterval(14 * day)))
    #expect(!lease.allowsChurches(now: t0.addingTimeInterval(40 * day)))
  }
  @Test func pastTheSessionsOwnEnd() {
    let lease = SessionLease(confirmedAt: t0, expiresAt: t0.addingTimeInterval(3 * day))
    #expect(lease.allowsChurches(now: t0.addingTimeInterval(2 * day)))
    #expect(!lease.allowsChurches(now: t0.addingTimeInterval(3 * day)))
  }
  @Test func aClockSetBackIsExpired() {
    let lease = SessionLease(confirmedAt: t0)
    #expect(lease.allowsChurches(now: t0.addingTimeInterval(-3600)))
    #expect(!lease.allowsChurches(now: t0.addingTimeInterval(-2 * day)))
  }
  @Test func eachConfirmationRenews() {
    let account = Account(id: "u", name: "N", email: "n@example.com", activeChurchId: "org_a", sessionExpiresAt: t0.addingTimeInterval(60 * day))
    let later = t0.addingTimeInterval(12 * day)
    let lease = SessionLease.confirmed(account, now: later)
    #expect(lease.allowsChurches(now: later.addingTimeInterval(13 * day)))
    #expect(lease.expiresAt == account.sessionExpiresAt)
  }
}
@Suite struct StorageInterplayTests {
  private func temp() -> URL { FileManager.default.temporaryDirectory.appendingPathComponent("wh-\(UUID().uuidString)", isDirectory: true) }
  @Test func savedKeysAgreeWithTheChurchScope() {
    let scope = ChurchScope(church: "org_a", token: LibraryToken())
    #expect(scope.key(SavedKey.songs) == SavedKey.songs(church: "org_a"))
    #expect(scope.key(SavedKey.services) == "org_a/services")
    #expect(scope.key(SavedKey.next) == "org_a/next")
    #expect(scope.key(SavedKey.service("svc_1")) == "org_a/service/svc_1")
  }
  @Test func aDeviceSongNeverEntersTheStemFolder() async throws {
    let root = temp()
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: root)
    let id = "dev_" + String(repeating: "a", count: 24)
    let stem = SongStem(id: "s", name: "Bass", group: "", mix: false, url: URL(string: "https://x.test/a.mp3")!, version: "ab12")
    let audio = SongAudio(songId: id, tier: "standard", tiers: [], stems: [stem], key: nil, bpm: nil, meter: nil, beats: [])
    await #expect(throws: APIError.refused("This song is on this device only.")) { _ = try await files.file(for: stem, in: audio) }
    #expect(!FileManager.default.fileExists(atPath: root.appendingPathComponent(id).path))
  }
  @Test func dedupeAndTidyLeaveTheDeviceLibraryAlone() async throws {
    let device = temp().appendingPathComponent("device-library", isDirectory: true)
    let song = device.appendingPathComponent("dev_" + String(repeating: "b", count: 24), isDirectory: true)
    try FileManager.default.createDirectory(at: song, withIntermediateDirectories: true)
    try Data(repeating: 1, count: 50).write(to: song.appendingPathComponent("bass.mp3"))
    let stems = temp()
    for church in ["c1", "c2"] {
      let folder = stems.appendingPathComponent(church).appendingPathComponent("standard", isDirectory: true)
      try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
      try Data(repeating: 1, count: 50).write(to: folder.appendingPathComponent("a1b2-bass.mp3"))
    }
    let files = StemFiles(api: WorshipHub(tokens: MemoryTokenStore()), root: stems)
    #expect(await files.dedupe() == 50)
    _ = await files.tidy(keep: [])
    await files.removeAll()
    #expect(FileManager.default.fileExists(atPath: song.appendingPathComponent("bass.mp3").path))
  }
  @Test func projectKeepsVersionKeysAndDocumentTypes() throws {
    let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("project.yml")
    let text = try String(contentsOf: url, encoding: .utf8)
    #expect(text.contains("CFBundleShortVersionString") && text.contains("CFBundleVersion") && text.contains("CFBundleDocumentTypes"))
  }
}
