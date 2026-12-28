import Foundation
import HTTPTypes
import OpenAPIRuntime
import Synchronization
import Testing
@testable import WorshipHubKit

/// Answers each request with what `respond` says, and remembers the requests.
final class FakeServer: ClientTransport {
  typealias Answer = (status: Int, json: String, headers: [String: String])
  private let respond: @Sendable (HTTPRequest) -> Answer
  private let seen = Mutex<[HTTPRequest]>([])
  var requests: [HTTPRequest] { seen.withLock { $0 } }

  init(_ respond: @escaping @Sendable (HTTPRequest) -> Answer) {
    self.respond = respond
  }

  func send(_ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String) async throws -> (HTTPResponse, HTTPBody?) {
    seen.withLock { $0.append(request) }
    let answer = respond(request)
    var fields = HTTPFields()
    fields[.contentType] = "application/json"
    for (name, value) in answer.headers { fields[HTTPField.Name(name)!] = value }
    return (HTTPResponse(status: .init(code: answer.status), headerFields: fields), HTTPBody(answer.json))
  }
}

private let base = URL(string: "https://x.test")!
private func hub(_ tokens: TokenStore = MemoryTokenStore(), _ respond: @escaping @Sendable (HTTPRequest) -> FakeServer.Answer) -> (WorshipHub, FakeServer, TokenStore) {
  let server = FakeServer(respond)
  return (WorshipHub(baseURL: base, tokens: tokens, transport: server), server, tokens)
}

private let songsJSON = """
  [{"id":"song_aaaaaaaaaaaaaaaaaaaaaaaa","title":"Amazing Grace","artist":null,"key":"G","bpm":72,"meter":3,"stems":true},
   {"id":"song_bbbbbbbbbbbbbbbbbbbbbbbb","title":"Chart only","artist":"Someone","key":null,"bpm":null,"meter":null,"stems":false}]
  """

@Suite struct SignIn {
  @Test func keepsTheTokenFromTheHeaderAndSendsItAfterwards() async throws {
    let (api, server, tokens) = hub { request in
      request.path == "/api/auth/sign-in/email-otp"
        ? (200, #"{"token":"raw","user":{"id":"u","name":"N","email":"n@example.com","emailVerified":true,"createdAt":"2026-12-27T16:58:10.289Z","updatedAt":"2026-12-27T16:58:10.289Z"}}"#, ["set-auth-token": "signed.token"])
        : (200, songsJSON, [:])
    }
    try await api.signIn(email: "n@example.com", code: "123456")
    #expect(tokens.read() == "signed.token")
    let songs = try await api.songs()
    #expect(server.requests.last?.headerFields[.authorization] == "Bearer signed.token")
    #expect(songs.map(\.title) == ["Amazing Grace", "Chart only"])
    #expect(songs[0].meter == 3 && songs[0].hasStems && songs[0].artist == nil)
    #expect(songs[1].bpm == nil && !songs[1].hasStems)
  }

  @Test func aWrongCodeStoresNothing() async throws {
    let (api, _, tokens) = hub(MemoryTokenStore("old")) { _ in (400, #"{"message":"Invalid OTP","code":"INVALID_OTP"}"#, [:]) }
    await #expect(throws: APIError.wrongCode) { try await api.signIn(email: "n@example.com", code: "000000") }
    #expect(tokens.read() == nil)
  }

  @Test func askingTooOftenSaysSo() async throws {
    let (api, server, _) = hub { _ in (429, #"{"error":"Too many tries."}"#, [:]) }
    await #expect(throws: APIError.tooManyTries) { try await api.requestCode(email: "n@example.com") }
    #expect(server.requests.first?.path == "/api/auth/app/request-code")
    #expect(server.requests.first?.headerFields[.authorization] == nil)
  }
}

@Suite struct Session {
  @Test func readsWhoIsSignedInAndTheirChurch() async throws {
    let (api, _, _) = hub(MemoryTokenStore("t")) { _ in
      (200, """
        {"session":{"id":"s","expiresAt":"2027-01-26T16:58:10.288Z","token":"raw","createdAt":"2026-12-27T16:58:10.289Z","updatedAt":"2026-12-27T16:58:10.289Z","userId":"u","ipAddress":null,"userAgent":null,"activeOrganizationId":"org_a"},
         "user":{"id":"u","name":"N","email":"n@example.com","emailVerified":true,"image":null,"createdAt":"2026-12-27T16:58:10.289Z","updatedAt":"2026-12-27T16:58:10.289Z","platformAdmin":false}}
        """, [:])
    }
    #expect(try await api.account() == Account(id: "u", name: "N", email: "n@example.com", activeChurchId: "org_a"))
  }

  @Test func anEndedSessionIsForgotten() async throws {
    let (api, _, tokens) = hub(MemoryTokenStore("t")) { _ in (200, "null", [:]) }
    #expect(try await api.account() == nil)
    #expect(tokens.read() == nil)
  }

  @Test func a401OnAChurchCallSignsOut() async throws {
    let (api, _, tokens) = hub(MemoryTokenStore("t")) { _ in (401, #"{"error":"unauthorized"}"#, [:]) }
    await #expect(throws: APIError.signedOut) { try await api.songs() }
    #expect(tokens.read() == nil)
  }

  @Test func noChurchYet() async throws {
    let (api, _, _) = hub(MemoryTokenStore("t")) { _ in (409, #"{"error":"no-active-church"}"#, [:]) }
    await #expect(throws: APIError.noActiveChurch) { try await api.songs() }
  }

  @Test func switchingChurchKeepsTheRenewedToken() async throws {
    let (api, _, tokens) = hub(MemoryTokenStore("old")) { _ in
      (200, #"{"id":"org_b","name":"B","slug":"b","logo":null,"createdAt":"2026-12-27T16:58:10.232Z","metadata":null}"#, ["set-auth-token": "new"])
    }
    try await api.setActiveChurch("org_b")
    #expect(tokens.read() == "new")
  }
}

@Suite struct Churches {
  @Test func readsChurchSettingsAsTextOrParsed() async throws {
    let (api, _, _) = hub(MemoryTokenStore("t")) { _ in
      (200, """
        [{"id":"org_a","name":"A","slug":"a","logo":null,"createdAt":"2026-12-27T16:58:10.229Z","metadata":"{\\"theme\\":{\\"brand\\":\\"#123456\\"}}"},
         {"id":"org_b","name":"B","slug":"b","createdAt":"2026-12-27T16:58:10.232Z","metadata":{"theme":{"brand":"#123456"}}},
         {"id":"org_c","name":"C","slug":"c","createdAt":"2026-12-27T16:58:10.232Z","metadata":null}]
        """, [:])
    }
    #expect(try await api.churches().map(\.slug) == ["a", "b", "c"])
  }
}

@Suite struct Stems {
  private let manifest = """
    {"title":"Example","stems":[
      {"file":"bass.mp3","name":"Bass","group":"","v":{"standard":"ab12cd34ef"},"src":{"standard":"made-from"}},
      {"file":"drums/kick%20in.mp3","group":"drums"},
      {"file":"drums/drums.mp3","name":"Drums","group":"drums","mix":true,"v":{"standard":"0011223344"}},
      {"file":"lead_vocals.mp3"}],
     "tiers":[{"id":"standard","bytes":1000},{"id":"original"}],
     "music":{"key":"G","bpm":72,"meter":4,"beats":[0,833,1666],"downbeats":[0]}}
    """

  @Test func readsTheManifestIntoStemsInBandOrderWithTheirAddresses() async throws {
    let json = manifest
    let (api, server, _) = hub(MemoryTokenStore("t")) { _ in (200, json, [:]) }
    let audio = try await api.songAudio("song_a")
    #expect(server.requests.first?.path == "/api/songs/song_a/stems/manifest.json")
    #expect(audio.tier == "standard")
    #expect(audio.stems.map(\.name) == ["lead vocals", "Drums", "kick in", "Bass"])
    #expect(audio.stems[0].url.absoluteString == "https://x.test/api/songs/song_a/stems/standard/lead_vocals.mp3")
    #expect(audio.stems[1].url.absoluteString == "https://x.test/api/songs/song_a/stems/standard/drums/drums.mp3?v=0011223344")
    #expect(audio.stems[2].url.absoluteString == "https://x.test/api/songs/song_a/stems/standard/drums/kick%20in.mp3")
    #expect(audio.stems[1].mix && !audio.stems[2].mix && audio.stems[2].group == "drums")
    #expect(audio.key == "G" && audio.bpm == 72 && audio.meter == 4)
    #expect(audio.beats.map(\.time) == [0, 0.833, 1.666])
    #expect(audio.beats.map(\.downbeat) == [true, false, false])
  }

  @Test func theOriginalSitsBesideTheManifest() async throws {
    let json = manifest
    let (api, _, _) = hub(MemoryTokenStore("t")) { _ in (200, json, [:]) }
    let audio = try await api.songAudio("song_a", quality: "original")
    #expect(audio.tier == "original")
    #expect(audio.stems.last?.url.absoluteString == "https://x.test/api/songs/song_a/stems/bass.mp3")
  }

  @Test func aSongWithoutStems() async throws {
    let (api, _, _) = hub(MemoryTokenStore("t")) { _ in (404, #"{"error":"not found"}"#, [:]) }
    await #expect(throws: APIError.refused("This song has no stems yet.")) { try await api.songAudio("song_a") }
  }
}
