import Foundation
import WorshipHubAPI

/// A service of the active church: one gathering on a date, with an optional time. Dates and times are wall-clock values
/// ("2027-01-03", "09:30"), no time zone.
public struct ServiceSummary: Sendable, Hashable, Identifiable, Codable {
  public let id: String
  public let date: String
  public let time: String?
  public let title: String?
  public let notes: String?
  /// how many songs its setlist has
  public let songs: Int
}

/// A line of a service: a song (in the key the service plays it), a plain item (prayer, offering), a header that groups the
/// lines under it, or an assignment (who serves where). Assignments are not part of the order.
public struct ServiceItem: Sendable, Hashable, Identifiable, Codable {
  public enum Kind: String, Sendable, Codable { case song, item, header, assignment }
  public struct Link: Sendable, Hashable, Codable {
    /// the address as the server has it (kept as text, so a line is saved back unchanged even when it isn't a valid URL)
    public let url: String
    public let label: String
    /// the address to open, when it is one
    public var address: URL? { URL(string: url) }
  }
  public let id: String
  public let kind: Kind
  public let songId: String?
  public let title: String
  /// the day's key; nil for the song's own
  public let key: String?
  public let songKey: String?
  /// the song is archived: the line keeps its name, but nothing of the song can be opened
  public let archived: Bool
  public let notes: String?
  public let links: [Link]
  /// who serves (an assignment), by name
  public let people: [String]
  /// the people's user ids, in the same order (nil: a person who is not a member of the church). The whole list is nil in a copy saved
  /// before the app knew ids, so an editor must not start from it.
  public var peopleIds: [String?]? = nil
}

public struct Service: Sendable, Hashable, Identifiable, Codable {
  public let id: String
  public let date: String
  public let time: String?
  public let title: String?
  public let notes: String?
  public let items: [ServiceItem]

  /// the order of the service (songs, items, headers), without the assignments
  public var order: [ServiceItem] { items.filter { $0.kind != .assignment } }
  public var assignments: [ServiceItem] { items.filter { $0.kind == .assignment } }
}

extension WorshipHub {
  /// The church's services, newest first.
  public func services() async throws -> [ServiceSummary] {
    try await call { () async throws -> [ServiceSummary] in
      switch try await client.listServices() {
      case .ok(let r):
        return try r.body.json.services.map { ServiceSummary(id: $0.id, date: $0.date, time: $0.time, title: $0.title, notes: $0.notes, songs: Int($0.songs)) }
      case .unauthorized: throw signedOut()
      case .conflict: throw APIError.noActiveChurch
      case .forbidden(let r): throw APIError.refused(try r.body.json.error)
      case .undocumented(let status, _): throw APIError.unexpected(status: status)
      }
    }
  }

  /// A service with its lines, in order.
  public func service(_ id: String) async throws -> Service? {
    try await call { () async throws -> Service? in
      switch try await client.getService(path: .init(serviceId: id)) {
      case .ok(let r): return Self.service(try r.body.json.service)
      case .notFound: return nil
      case .unauthorized: throw signedOut()
      case .conflict: throw APIError.noActiveChurch
      case .forbidden(let r): throw APIError.refused(try r.body.json.error)
      case .undocumented(let status, _): throw APIError.unexpected(status: status)
      }
    }
  }

  /// The first service on or after `from` ("2027-01-03", today by default), with its lines; nil when there is none.
  public func nextService(from: String = WorshipHub.today()) async throws -> Service? {
    try await call { () async throws -> Service? in
      switch try await client.getNextService(query: .init(from: from)) {
      case .ok(let r): return try r.body.json.service.map(Self.service)
      case .badRequest(let r): throw APIError.refused(try r.body.json.error)
      case .unauthorized: throw signedOut()
      case .conflict: throw APIError.noActiveChurch
      case .forbidden(let r): throw APIError.refused(try r.body.json.error)
      case .undocumented(let status, _): throw APIError.unexpected(status: status)
      }
    }
  }

  /// Today on this device's calendar, "2027-01-03".
  public static func today(_ now: Date = Date(), calendar: Calendar = .current) -> String {
    let c = calendar.dateComponents([.year, .month, .day], from: now)
    return String(format: "%04d-%02d-%02d", c.year ?? 0, c.month ?? 0, c.day ?? 0)
  }

  static func service(_ s: Components.Schemas.Service) -> Service {
    Service(
      id: s.id, date: s.date, time: s.time, title: s.title, notes: s.notes,
      items: s.items.map { i in
        ServiceItem(
          id: i.id, kind: ServiceItem.Kind(rawValue: i.kind.rawValue) ?? .item, songId: i.songId, title: i.title, key: i.key, songKey: i.songKey,
          archived: i.archived, notes: i.notes,
          links: i.links.map { ServiceItem.Link(url: $0.url, label: $0.label) },
          people: i.people.map(\.name), peopleIds: i.people.map(\.userId)
        )
      }
    )
  }
}
