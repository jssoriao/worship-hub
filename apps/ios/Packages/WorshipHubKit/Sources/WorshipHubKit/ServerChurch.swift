import Foundation
import HTTPTypes
import OpenAPIRuntime
import Synchronization
/// Where the church the person chose while the server could not be told is kept (a church id, account level).
public protocol PendingChurchStore: Sendable {
  func read() -> String?
  func write(_ churchId: String?)
}
/// In memory: tests and previews.
public final class MemoryPendingStore: PendingChurchStore {
  private let value: Mutex<String?>
  public init(_ churchId: String? = nil) { value = Mutex(churchId) }
  public func read() -> String? { value.withLock { $0 } }
  public func write(_ churchId: String?) { value.withLock { $0 = churchId } }
}
/// On this device, apart from the saved answers (so the kit stays testable).
public final class DefaultsPendingStore: PendingChurchStore, @unchecked Sendable {
  private let defaults: UserDefaults
  private let key = "pendingChurch"
  public init(suite: String = "dev.jssoriao.worshiphub.server") { defaults = UserDefaults(suiteName: suite) ?? .standard }
  public func read() -> String? { defaults.string(forKey: key) }
  public func write(_ churchId: String?) { defaults.set(churchId, forKey: key) }
}
/// Keeps the server's active church in step with the church the person chose. A church chosen offline is only a wish here
/// (`wanted`); before any church request goes out, `ensure` tells the server. Concurrent callers share one attempt.
public actor ServerChurch {
  private let store: any PendingChurchStore
  private var busy = false
  private var waiters: [CheckedContinuation<Void, Never>] = []
  public init(store: any PendingChurchStore) { self.store = store }
  /// Told the church id when a request found out the person is no longer in it (every loader gets this the same way).
  private let removal = Mutex<(@Sendable (String) -> Void)?>(nil)
  public nonisolated func onRemoved(_ handler: (@Sendable (String) -> Void)?) { removal.withLock { $0 = handler } }
  nonisolated func notifyRemoved(_ churchId: String) { removal.withLock { $0 }?(churchId) }
  /// the church to put the server on, if the person chose one the server was not told about
  public nonisolated var wanted: String? { store.read() }
  public nonisolated func want(_ churchId: String) { store.write(churchId) }
  public nonisolated func clear() { store.write(nil) }
  private func acquire() async {
    if busy { await withCheckedContinuation { waiters.append($0) } } else { busy = true }
  }
  private func release() {
    if waiters.isEmpty { busy = false } else { waiters.removeFirst().resume() }
  }
  /// Tells the server about the wanted church (nothing to do when there is none). One attempt at a time: callers that waited find
  /// it done. Throws what `activate` throws; the wish stays.
  public func ensure(_ activate: (String) async throws -> Void) async throws {
    guard store.read() != nil else { return }
    await acquire()
    defer { release() }
    while let id = store.read() {
      try await activate(id)
      // a newer choice made meanwhile stays wanted (and is told next)
      if store.read() == id { store.write(nil) }
    }
  }
}
/// Puts the server on the wanted church before any church request is sent.
struct ChurchGateMiddleware: ClientMiddleware {
  /// operations that are about the account, not a church
  static let open: Set<String> = ["getSession", "listMyChurches", "setActiveChurch", "signInWithCode", "requestSignInCode", "signOut", "getAuthStatus"]
  let server: ServerChurch
  let tokens: any TokenStore
  func intercept(
    _ request: HTTPRequest,
    body: HTTPBody?,
    baseURL: URL,
    operationID: String,
    next: @Sendable (HTTPRequest, HTTPBody?, URL) async throws -> (HTTPResponse, HTTPBody?)
  ) async throws -> (HTTPResponse, HTTPBody?) {
    guard !Self.open.contains(operationID) else { return try await next(request, body, baseURL) }
    let tokens = tokens
    // the church whose activation this call made last: the one a refusal is about (the wish may have moved on meanwhile)
    let tried = Mutex<String?>(nil)
    do {
      try await server.ensure { id in
        tried.withLock { $0 = id }
        try await Self.activate(id, like: request, baseURL: baseURL, tokens: tokens, next: next)
      }
    } catch let error as APIError {
      // the first request after the network came back may be any loader's: the cleanup is told here, once, for all of them
      if error == .notInChurch, let failed = tried.withLock({ $0 }) { server.notifyRemoved(failed) }
      throw error
    } catch {
      throw APIError.churchNotSynced
    }
    // the token is read after the church is put in step, so a renewed one goes on this request
    return try await next(request, body, baseURL)
  }
  /// The set-active call, made through the rest of the chain (the token header goes on, a renewed token is kept).
  static func activate(
    _ churchId: String, like request: HTTPRequest, baseURL: URL, tokens: any TokenStore,
    next: @Sendable (HTTPRequest, HTTPBody?, URL) async throws -> (HTTPResponse, HTTPBody?)
  ) async throws {
    var call = request
    call.method = .post
    call.path = "/api/auth/organization/set-active"
    call.headerFields[.contentType] = "application/json"
    call.headerFields[.accept] = "application/json"
    let json = try JSONSerialization.data(withJSONObject: ["organizationId": churchId])
    let response: HTTPResponse
    do {
      (response, _) = try await next(call, HTTPBody(json), baseURL)
    } catch {
      throw APIError.churchNotSynced
    }
    try WorshipHub.activeChurchAnswer(status: response.status.code, ourJSON: response.headerFields[.contentType]?.lowercased().contains("json") == true, tokens: tokens)
  }
}
extension WorshipHub {
  /// What a set-active answer means. Shared by the gate and `setActiveChurch`.
  static func activeChurchAnswer(status: Int, ourJSON: Bool, tokens: any TokenStore) throws {
    switch status {
    case 200: return
    case 401:
      if ourJSON { tokens.save(nil); throw APIError.signedOut }
      throw APIError.unavailable
    case 400, 403, 404: throw ourJSON ? APIError.notInChurch : APIError.unavailable
    case 429: throw APIError.tooManyTries
    default: throw APIError.unexpected(status: status)
    }
  }
  /// How long a church switch or the session check waits for a network that accepts and never answers.
  public static let networkWait: Double = 8
  /// `work`, or a timed-out error (an unreachable one) after `seconds`.
  static func within<T: Sendable>(_ seconds: Double, _ work: @escaping @Sendable () async throws -> T) async throws -> T {
    try await withThrowingTaskGroup(of: T.self) { group in
      group.addTask { try await work() }
      group.addTask {
        try await Task.sleep(for: .seconds(seconds))
        throw URLError(.timedOut)
      }
      defer { group.cancelAll() }
      guard let first = try await group.next() else { throw URLError(.timedOut) }
      return first
    }
  }
  /// Reports a removal found by a request (see `ServerChurch.onRemoved`).
  public func onChurchRemoved(_ handler: (@Sendable (String) -> Void)?) { serverChurch.onRemoved(handler) }
  /// The church the server must be put on before the next church request (nil: none).
  public var wantedChurch: String? { serverChurch.wanted }
  /// The person chose this church while the server could not be told: nothing church-related is asked until it is.
  public func wantChurch(_ churchId: String) { serverChurch.want(churchId) }
  public func clearWantedChurch() { serverChurch.clear() }
  /// Tells the server about a church chosen offline. Throws `churchNotSynced` (cannot reach), `notInChurch` (removed), `signedOut`.
  /// `reportRemoval`: a file loader's call, which tells `onChurchRemoved` like the gate does (the app's own start and switch handle the answer themselves).
  public func ensureChurch(reportRemoval: Bool = false) async throws {
    let tried = Mutex<String?>(nil)
    do {
      try await Self.within(Self.networkWait) {
        try await self.serverChurch.ensure { id in
          tried.withLock { $0 = id }
          try await self.setActiveChurch(id)
        }
      }
    } catch let error as APIError {
      if reportRemoval, error == .notInChurch, let failed = tried.withLock({ $0 }) { serverChurch.notifyRemoved(failed) }
      throw error
    } catch {
      throw error.isUnreachable ? APIError.churchNotSynced : error
    }
  }
}
