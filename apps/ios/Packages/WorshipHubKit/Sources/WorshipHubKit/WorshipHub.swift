import Foundation
import OpenAPIRuntime
import OpenAPIURLSession
import WorshipHubAPI

/// The Worship Hub API as the app uses it: sign-in with an emailed code, churches, songs. Everything goes through the client
/// generated from contracts/openapi.json; this keeps the screens away from its generated names.
public struct WorshipHub: Sendable {
  /// The live site.
  public static let production = URL(string: "https://worshiphub.jssoriao.dev")!

  let client: Client
  let tokens: any TokenStore
  /// where the API is (song files are fetched from it directly)
  public let baseURL: URL
  /// how song files (charts, manifests) are fetched: plain HTTP, so their ETags and Range work
  public typealias FetchFile = @Sendable (URLRequest) async throws -> (Data, HTTPURLResponse)
  let fetchFile: FetchFile

  /// Every request of the app goes through this session. It keeps no cookies: the app signs in with a Bearer token, and a
  /// cookie sent without an Origin header (native apps send none) makes the server refuse the request as cross-site.
  public static let session: URLSession = {
    let configuration = URLSessionConfiguration.default
    configuration.httpCookieStorage = nil
    configuration.httpShouldSetCookies = false
    configuration.httpCookieAcceptPolicy = .never
    return URLSession(configuration: configuration)
  }()

  /// Removes cookies an earlier build stored for the site (they were sent with every request and broke sign-in).
  public static func forgetCookies(for url: URL = production) {
    let storage = HTTPCookieStorage.shared
    for cookie in storage.cookies(for: url) ?? [] { storage.deleteCookie(cookie) }
  }

  public static let urlSessionFetch: FetchFile = { request in
    let (data, response) = try await WorshipHub.session.data(for: request)
    guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
    return (data, http)
  }

  public init(baseURL: URL = WorshipHub.production, tokens: any TokenStore, transport: any ClientTransport = URLSessionTransport(configuration: .init(session: WorshipHub.session)), fetchFile: @escaping FetchFile = WorshipHub.urlSessionFetch) {
    self.tokens = tokens
    self.baseURL = baseURL
    self.fetchFile = fetchFile
    WorshipHub.forgetCookies(for: baseURL)
    client = Client(
      serverURL: baseURL,
      // Better Auth's times have milliseconds ("2026-12-27T16:58:10.289Z")
      configuration: Configuration(dateTranscoder: .iso8601WithFractionalSeconds),
      transport: transport,
      middlewares: [AuthMiddleware(tokens: tokens)]
    )
  }

  /// A token is stored. It may still have ended on the server: `account()` says for sure.
  public var hasSession: Bool { tokens.read() != nil }

  // MARK: Sign-in

  /// Emails a 6-digit code. The answer is the same whether or not the address is on a team list.
  public func requestCode(email: String) async throws {
    switch try await client.requestSignInCode(body: .json(.init(email: email))) {
    case .ok: return
    case .badRequest(let r): throw APIError.refused(try r.body.json.error)
    case .tooManyRequests: throw APIError.tooManyTries
    case .undocumented(let status, _): throw APIError.unexpected(status: status)
    }
  }

  /// Redeems the code. The session token arrives in a header and is stored by the middleware.
  public func signIn(email: String, code: String) async throws {
    // a token left from an earlier session must not pass for the new one
    tokens.save(nil)
    switch try await client.signInWithCode(body: .json(.init(email: email, otp: code))) {
    case .ok:
      guard hasSession else { throw APIError.unexpected(status: 200) }
    case .tooManyRequests: throw APIError.tooManyTries
    case .badRequest, .unauthorized, .notFound: throw APIError.wrongCode
    // refused before the code was checked (not a wrong code)
    case .forbidden: throw APIError.unexpected(status: 403)
    case .internalServerError: throw APIError.unexpected(status: 500)
    case .undocumented(let status, _): throw APIError.unexpected(status: status)
    }
  }

  /// Who is signed in, or `nil` when the stored session no longer works (the token is then forgotten).
  public func account() async throws -> Account? {
    guard hasSession else { return nil }
    switch try await client.getSession(query: .init()) {
    case .ok(let r):
      guard let found = try r.body.json else {
        tokens.save(nil)
        return nil
      }
      return Account(id: found.user.id, name: found.user.name, email: found.user.email, activeChurchId: found.session.activeOrganizationId)
    case .unauthorized:
      tokens.save(nil)
      return nil
    case .tooManyRequests: throw APIError.tooManyTries
    case .badRequest, .forbidden, .notFound: throw APIError.unexpected(status: 400)
    case .internalServerError: throw APIError.unexpected(status: 500)
    case .undocumented(let status, _): throw APIError.unexpected(status: status)
    }
  }

  /// Forgets the session here and ends it on the server (best effort: offline, it just ends here).
  public func signOut() async {
    _ = try? await client.signOut(body: .json(.init()))
    tokens.save(nil)
  }

  // MARK: Churches

  public func churches() async throws -> [Church] {
    switch try await client.listMyChurches() {
    case .ok(let r): return try r.body.json.map { Church(id: $0.id, name: $0.name, slug: $0.slug) }
    case .unauthorized: throw signedOut()
    case .tooManyRequests: throw APIError.tooManyTries
    case .badRequest, .forbidden, .notFound: throw APIError.unexpected(status: 400)
    case .internalServerError: throw APIError.unexpected(status: 500)
    case .undocumented(let status, _): throw status == 401 ? signedOut() : APIError.unexpected(status: status)
    }
  }

  /// Makes `churchId` the session's church: every church call after this is about it.
  public func setActiveChurch(_ churchId: String) async throws {
    switch try await client.setActiveChurch(body: .json(.init(organizationId: churchId))) {
    case .ok: return
    case .unauthorized: throw signedOut()
    case .forbidden, .badRequest, .notFound: throw APIError.refused("You're not in that church.")
    case .tooManyRequests: throw APIError.tooManyTries
    case .internalServerError: throw APIError.unexpected(status: 500)
    case .undocumented(let status, _): throw APIError.unexpected(status: status)
    }
  }

  // MARK: Songs

  /// The active church's songs that are not archived, by title.
  public func songs() async throws -> [Song] {
    switch try await client.listSongs() {
    case .ok(let r):
      return try r.body.json.map {
        Song(id: $0.id, title: $0.title, artist: $0.artist, key: $0.key, bpm: $0.bpm, meter: $0.meter.map { Int($0) }, hasStems: $0.stems)
      }
    case .unauthorized: throw signedOut()
    case .conflict: throw APIError.noActiveChurch
    case .forbidden(let r): throw APIError.refused(try r.body.json.error)
    case .undocumented(let status, _): throw APIError.unexpected(status: status)
    }
  }

  /// The session ended on the server: forget it here too.
  func signedOut() -> APIError {
    tokens.save(nil)
    return .signedOut
  }
}
