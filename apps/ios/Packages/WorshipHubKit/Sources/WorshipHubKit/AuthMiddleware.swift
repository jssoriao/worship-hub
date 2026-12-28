import Foundation
import HTTPTypes
import OpenAPIRuntime

/// Sends the session token as `Authorization: Bearer <token>`, and keeps the one the server hands back in `set-auth-token`
/// (at sign-in, and again when the session is renewed or the church is switched).
struct AuthMiddleware: ClientMiddleware {
  static let tokenHeader = HTTPField.Name("set-auth-token")!
  let tokens: any TokenStore

  func intercept(
    _ request: HTTPRequest,
    body: HTTPBody?,
    baseURL: URL,
    operationID: String,
    next: @Sendable (HTTPRequest, HTTPBody?, URL) async throws -> (HTTPResponse, HTTPBody?)
  ) async throws -> (HTTPResponse, HTTPBody?) {
    var request = request
    if let token = tokens.read() {
      request.headerFields[.authorization] = "Bearer \(token)"
    }
    let (response, responseBody) = try await next(request, body, baseURL)
    if let fresh = response.headerFields[Self.tokenHeader], !fresh.isEmpty {
      tokens.save(fresh)
    }
    return (response, responseBody)
  }
}
