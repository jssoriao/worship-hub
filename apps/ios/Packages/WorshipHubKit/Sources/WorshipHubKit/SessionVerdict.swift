import Foundation
import OpenAPIRuntime
/// What a failed or odd answer means for the session. Only a definite answer from our API that the session ended signs the person
/// out; a timeout, no network, a 5xx, a captive portal's page or garbage never does.
public enum SessionVerdict: Sendable, Equatable {
  /// the server said the session is over (401 in our JSON shape, or the session answered `null`)
  case ended
  /// the network is not there
  case offline
  /// the server (or something in between) did not give a usable answer
  case unavailable
  /// A plain HTTP answer. `ourJSON`: the body is the API's own JSON (`{"error": ...}`), not a page from a proxy or portal.
  public static func classify(status: Int, ourJSON: Bool) -> SessionVerdict {
    status == 401 && ourJSON ? .ended : .unavailable
  }
  public static func classify(_ error: Error) -> SessionVerdict {
    if let api = error.apiError {
      switch api {
      case .signedOut: return .ended
      default: return error.isOffline ? .offline : .unavailable
      }
    }
    return error.isOffline ? .offline : .unavailable
  }
  /// Whether a response header says the body is JSON.
  public static func isJSON(_ response: HTTPURLResponse) -> Bool {
    (response.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased().contains("json")
  }
}
extension Error {
  /// The app's own error, also when the generated client wrapped it.
  public var apiError: APIError? {
    if let error = self as? APIError { return error }
    if let error = self as? ClientError { return error.underlyingError.apiError }
    return nil
  }
  /// Offline, or the server could not give a usable answer (5xx, a page that is not ours, garbage, a church that could not be put
  /// in step): the screens show what is saved and a calm offline note, never raw text and never a sign-out.
  public var isUnreachable: Bool {
    if let api = apiError {
      switch api {
      case .churchNotSynced, .unavailable: return true
      case .unexpected(let status): return status >= 500
      default: return false
      }
    }
    if isOffline { return true }
    if let client = self as? ClientError {
      // not a network error and not ours: the answer could not be read
      return !(client.underlyingError is URLError)
    }
    return self is DecodingError
  }
}
