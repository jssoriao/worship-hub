import Foundation
import OpenAPIRuntime
import WorshipHubAPI

/// Planning services (editors and up): the calls, and the pure rules the editor screens use. The rules mirror the web's
/// (`apps/web/src/api/services.ts`, `shared/assignments.ts`); the server stays the authority and says no with its own message.

/// The person has no right to plan services in this church (the server answered 403). The screens ask the permission again.
public enum PlanError: Error, Equatable, LocalizedError {
  case notAllowed
  /// the library changed (a church switch) between the tap and the write: nothing was sent
  case churchChanged
  public var errorDescription: String? {
    switch self {
    case .notAllowed: "You can't plan services here."
    case .churchChanged: "The church changed before this was saved. Nothing was saved."
    }
  }
}

/// A member of the church, to pick who serves.
public struct ServicePerson: Sendable, Hashable, Identifiable {
  public let id: String
  public let name: String
}

/// Who serves in a line: a member of the church (`userId`, shown by their current `name`) or anyone else (`userId` nil, the name typed).
public struct ServiceLinePerson: Sendable, Hashable {
  public var userId: String?
  public var name: String
  public init(userId: String?, name: String) {
    self.userId = userId
    self.name = name
  }
}

/// A line of a service being edited. `serverId` is the line's id on the server (nil for a line added here); `id` is stable on screen.
public struct ServiceLine: Sendable, Hashable, Identifiable {
  public var id: String
  public var serverId: String?
  public var kind: ServiceItem.Kind
  public var songId: String?
  public var title: String
  /// the day's key; empty is the song's own
  public var key: String
  public var songKey: String?
  public var archived: Bool
  public var notes: String
  public var links: [ServiceItem.Link]
  public var people: [ServiceLinePerson]
}

/// The details of a service as the form holds them.
public struct ServiceDetails: Sendable, Hashable {
  /// "2027-01-03"
  public var date: String
  /// "09:30", nil for no time
  public var time: String?
  public var title: String
  public var notes: String
  public init(date: String, time: String?, title: String, notes: String) {
    self.date = date
    self.time = time
    self.title = title
    self.notes = notes
  }
  public init(_ service: Service) {
    self.init(date: service.date, time: service.time, title: service.title ?? "", notes: service.notes ?? "")
  }
}

/// What changed in a service's details: only the fields that differ are sent.
public struct ServicePatch: Sendable, Equatable {
  public var date: String?
  /// nil: unchanged; .some(nil): the time is removed
  public var time: String??
  /// an empty text removes the title
  public var title: String?
  public var notes: String?
  public var isEmpty: Bool { date == nil && time == nil && title == nil && notes == nil }
}

public enum ServiceEditRules {
  public static let titleMax = 120
  public static let notesMax = 1000
  public static let lineNotesMax = 4000
  public static let keyMax = 12
  public static let maxLines = 100
  public static let maxLinks = 10
  public static let peopleMax = 8
  public static let nameMax = 120
  /// The places people serve, offered first. Copied from `apps/web/src/shared/assignments.ts` (`DEFAULT_ASSIGNMENTS`): keep the two lists the same.
  public static let defaultAssignments = [
    "Lead Vocals", "Backing Vocals", "Main Keyboard", "Aux Keyboard", "Acoustic Guitar", "Rhythm Guitar", "Lead Guitar", "Drums", "Bass Guitar",
    "Audio", "Multimedia", "Livestream Audio", "IEM Audio",
  ]

  /// "lead  vocals" is "Lead Vocals": trimmed, spaces collapsed, case ignored.
  public static func normalized(_ name: String) -> String {
    name.split(whereSeparator: \.isWhitespace).joined(separator: " ").lowercased()
  }
  public static func sameName(_ a: String, _ b: String) -> Bool { normalized(a) == normalized(b) }

  /// The suggestions that no assignment uses yet.
  public static func suggestions(used: [String]) -> [String] {
    defaultAssignments.filter { name in !used.contains { sameName($0, name) } }
  }

  // MARK: Details

  /// A real calendar date written "2027-01-03".
  public static func isRealDate(_ text: String) -> Bool {
    let parts = text.split(separator: "-", omittingEmptySubsequences: false)
    guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
      let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2])
    else { return false }
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "UTC")!
    guard let date = calendar.date(from: DateComponents(year: y, month: m, day: d)) else { return false }
    let back = calendar.dateComponents([.year, .month, .day], from: date)
    return back.year == y && back.month == m && back.day == d
  }

  /// "09:30" (24 hours).
  public static func isTime(_ text: String) -> Bool {
    let parts = text.split(separator: ":", omittingEmptySubsequences: false)
    guard parts.count == 2, parts[0].count == 2, parts[1].count == 2, let h = Int(parts[0]), let m = Int(parts[1]) else { return false }
    return (0...23).contains(h) && (0...59).contains(m)
  }

  /// What is wrong with the details, in words for the person; nil when they can be sent.
  public static func problem(_ details: ServiceDetails) -> String? {
    if !isRealDate(details.date) { return "Pick a real date." }
    if let time = details.time, !isTime(time) { return "Use a time like 09:30." }
    if details.title.trimmingCharacters(in: .whitespacesAndNewlines).count > titleMax { return "The title is too long (\(titleMax) letters at most)." }
    if details.notes.trimmingCharacters(in: .whitespacesAndNewlines).count > notesMax { return "The notes are too long (\(notesMax) letters at most)." }
    return nil
  }

  /// The fields of `edited` that differ from the service (texts are compared trimmed, as the server stores them).
  public static func patch(from service: Service, to edited: ServiceDetails) -> ServicePatch {
    let old = ServiceDetails(service)
    var patch = ServicePatch()
    if edited.date != old.date { patch.date = edited.date }
    if edited.time != old.time { patch.time = .some(edited.time) }
    let title = edited.title.trimmingCharacters(in: .whitespacesAndNewlines)
    if title != old.title.trimmingCharacters(in: .whitespacesAndNewlines) { patch.title = title }
    let notes = edited.notes.trimmingCharacters(in: .whitespacesAndNewlines)
    if notes != old.notes.trimmingCharacters(in: .whitespacesAndNewlines) { patch.notes = notes }
    return patch
  }

  // MARK: Lines

  /// The lines of a service to edit. nil when an assignment's people come without their ids (a copy saved by an older app): editing from
  /// it would turn members into plain names, so the editor waits for a fresh answer.
  public static func lines(of service: Service) -> [ServiceLine]? {
    var found: [ServiceLine] = []
    for item in service.items {
      if item.kind == .assignment, !item.people.isEmpty {
        guard let ids = item.peopleIds, ids.count == item.people.count else { return nil }
        found.append(line(item, zip(item.people, ids).map { ServiceLinePerson(userId: $1, name: $0) }))
      } else {
        found.append(line(item, []))
      }
    }
    return found
  }

  private static func line(_ item: ServiceItem, _ people: [ServiceLinePerson]) -> ServiceLine {
    ServiceLine(
      id: item.id, serverId: item.id, kind: item.kind, songId: item.songId, title: item.title, key: item.key ?? "", songKey: item.songKey,
      archived: item.archived, notes: item.notes ?? "", links: item.links, people: people)
  }

  public static func newLine(kind: ServiceItem.Kind, title: String = "", song: Song? = nil) -> ServiceLine {
    ServiceLine(
      id: "new-" + UUID().uuidString, serverId: nil, kind: kind, songId: song?.id, title: song?.title ?? title.trimmingCharacters(in: .whitespacesAndNewlines),
      key: "", songKey: song?.key, archived: false, notes: "", links: [], people: [])
  }

  /// What is wrong with the list, in words for the person; nil when it can be sent.
  public static func problem(_ lines: [ServiceLine]) -> String? {
    if lines.count > maxLines { return "That is a long setlist (\(maxLines) lines at most)." }
    var seen = Set<String>()
    for line in lines {
      if let id = line.serverId, !seen.insert(id).inserted { return "The same line is listed twice." }
      let title = line.title.trimmingCharacters(in: .whitespacesAndNewlines)
      switch line.kind {
      case .song:
        if line.songId == nil && title.isEmpty { return "Give every line a name or a song." }
        if line.key.trimmingCharacters(in: .whitespacesAndNewlines).count > keyMax { return "A key is \(keyMax) letters at most." }
      case .item, .header, .assignment:
        if title.isEmpty { return "Give every line a name." }
        if title.count > titleMax { return "A name is \(titleMax) letters at most." }
      }
      if line.notes.trimmingCharacters(in: .whitespacesAndNewlines).count > lineNotesMax { return "A line's notes are too long." }
      if line.people.count > peopleMax { return "An assignment has \(peopleMax) people at most." }
      for person in line.people where person.userId == nil && person.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return "Give every person a name." }
      for person in line.people where person.name.count > nameMax { return "A name is \(nameMax) letters at most." }
    }
    return nil
  }

  /// A line past the next one of the same list (the order, or the assignments), up (-1) or down (1). The lines of the other list stay put.
  public static func move(_ lines: [ServiceLine], id: String, by step: Int) -> [ServiceLine] {
    guard let i = lines.firstIndex(where: { $0.id == id }), step == 1 || step == -1 else { return lines }
    let same = lines[i].kind == .assignment
    var j = i + step
    while j >= 0, j < lines.count, (lines[j].kind == .assignment) != same { j += step }
    guard j >= 0, j < lines.count else { return lines }
    var next = lines
    next.swapAt(i, j)
    return next
  }

  public static func remove(_ lines: [ServiceLine], id: String) -> [ServiceLine] { lines.filter { $0.id != id } }

  /// Adds a line to its list: the order gets it after the last line of the order, the assignments at the end.
  public static func adding(_ line: ServiceLine, to lines: [ServiceLine]) -> [ServiceLine] {
    guard line.kind != .assignment, let last = lines.lastIndex(where: { $0.kind != .assignment }) else { return lines + [line] }
    var next = lines
    next.insert(line, at: last + 1)
    return next
  }

  /// `person` joins the line's people unless it is full or the same person is there already.
  public static func adding(_ person: ServiceLinePerson, to people: [ServiceLinePerson]) -> [ServiceLinePerson] {
    let name = person.name.trimmingCharacters(in: .whitespacesAndNewlines)
    guard people.count < peopleMax else { return people }
    if let id = person.userId {
      if people.contains(where: { $0.userId == id }) { return people }
    } else {
      if name.isEmpty || people.contains(where: { $0.userId == nil && sameName($0.name, name) }) { return people }
    }
    return people + [ServiceLinePerson(userId: person.userId, name: name)]
  }

  /// The `key` to send: trimmed, nil for the song's own.
  static func sentKey(_ line: ServiceLine) -> String? {
    guard line.kind == .song else { return nil }
    let key = line.key.trimmingCharacters(in: .whitespacesAndNewlines)
    return key.isEmpty ? nil : key
  }

  /// The body of the PUT: every line with what it keeps (a header has no key, notes or links; an assignment no key or links).
  static func wire(_ lines: [ServiceLine]) -> [Operations.SaveServiceItems.Input.Body.JsonPayload.ItemsPayloadPayload] {
    typealias Item = Operations.SaveServiceItems.Input.Body.JsonPayload.ItemsPayloadPayload
    return lines.map { line in
      let notes = line.notes.trimmingCharacters(in: .whitespacesAndNewlines)
      let title = line.title.trimmingCharacters(in: .whitespacesAndNewlines)
      return Item(
        id: line.serverId,
        kind: Item.KindPayload(rawValue: line.kind.rawValue),
        songId: line.kind == .song ? line.songId : nil,
        title: line.kind == .song && line.songId != nil ? nil : title,
        key: sentKey(line),
        notes: line.kind == .header || notes.isEmpty ? nil : notes,
        links: line.kind == .song ? line.links.map { .init(url: $0.url, label: $0.label) } : [],
        people: line.kind == .assignment
          ? line.people.map { $0.userId.map { id in .init(userId: id, name: nil) } ?? .init(userId: nil, name: $0.name.trimmingCharacters(in: .whitespacesAndNewlines)) }
          : []
      )
    }
  }
}

extension WorshipHub {
  /// Whether the person may plan services in the active church: the server's own table answers for their role.
  public func canPlanServices() async throws -> Bool {
    let permissions = try OpenAPIObjectContainer(unvalidatedValue: ["service": ["plan"]])
    return try await call { () async throws -> Bool in
      switch try await client.hasPermission(body: .json(.init(permissions: permissions))) {
      case .ok(let r): return try r.body.json.success
      case .unauthorized: throw signedOut()
      case .forbidden, .notFound, .badRequest: return false
      case .tooManyRequests: throw APIError.tooManyTries
      case .internalServerError: throw APIError.unexpected(status: 500)
      case .undocumented(let status, _): throw status == 401 ? signedOut() : APIError.unexpected(status: status)
      }
    }
  }

  /// The church's people by name, to pick who serves. Needs the right to plan.
  public func servicePeople() async throws -> [ServicePerson] {
    try await call { () async throws -> [ServicePerson] in
      switch try await client.listServicePeople() {
      case .ok(let r): return try r.body.json.people.map { ServicePerson(id: $0.id, name: $0.name) }
      case .unauthorized: throw signedOut()
      case .conflict: throw APIError.noActiveChurch
      case .forbidden: throw PlanError.notAllowed
      case .undocumented(let status, _): throw APIError.unexpected(status: status)
      }
    }
  }

  /// Adds a service. The server refuses a second service at the same date and time.
  public func createService(_ details: ServiceDetails) async throws -> Service {
    if let problem = ServiceEditRules.problem(details) { throw APIError.refused(problem) }
    return try await call { () async throws -> Service in
      let body = Operations.CreateService.Input.Body.JsonPayload(
        date: details.date, time: details.time, title: Self.sent(details.title), notes: Self.sent(details.notes))
      switch try await client.createService(body: .json(body)) {
      case .created(let r): return Self.service(try r.body.json.service)
      case .badRequest(let r): throw APIError.refused(try r.body.json.error)
      case .unauthorized: throw signedOut()
      case .forbidden: throw PlanError.notAllowed
      case .conflict(let r): throw APIError.refused(try r.body.json.error)
      case .undocumented(let status, _): throw APIError.unexpected(status: status)
      }
    }
  }

  /// Changes the fields in `patch`; nil when the service is gone.
  public func updateService(_ id: String, _ patch: ServicePatch) async throws -> Service? {
    if let date = patch.date, !ServiceEditRules.isRealDate(date) { throw APIError.refused("Pick a real date.") }
    if let time = patch.time, let time, !ServiceEditRules.isTime(time) { throw APIError.refused("Use a time like 09:30.") }
    // the generated body cannot say "time: null" (an absent field and null look the same to it), so removing the time is sent by hand
    if let time = patch.time, time == nil { return try await updateServiceRaw(id, patch) }
    return try await call { () async throws -> Service? in
      let body = Operations.UpdateService.Input.Body.JsonPayload(date: patch.date, time: patch.time ?? nil, title: patch.title, notes: patch.notes)
      switch try await client.updateService(path: .init(serviceId: id), body: .json(body)) {
      case .ok(let r): return Self.service(try r.body.json.service)
      case .notFound: return nil
      case .badRequest(let r): throw APIError.refused(try r.body.json.error)
      case .unauthorized: throw signedOut()
      case .forbidden: throw PlanError.notAllowed
      case .conflict(let r): throw APIError.refused(try r.body.json.error)
      case .undocumented(let status, _): throw APIError.unexpected(status: status)
      }
    }
  }

  private struct ServiceAnswer: Decodable { let service: Components.Schemas.Service }
  private struct ErrorAnswer: Decodable { let error: String }

  private func updateServiceRaw(_ id: String, _ patch: ServicePatch) async throws -> Service? {
    try await ensureChurch()
    var fields: [String: Any] = ["time": NSNull()]
    if let date = patch.date { fields["date"] = date }
    if let title = patch.title { fields["title"] = title }
    if let notes = patch.notes { fields["notes"] = notes }
    var request = fileRequest(baseURL.appendingPathComponent("api/church/services/\(id)"))
    request.httpMethod = "PATCH"
    request.setValue("application/json", forHTTPHeaderField: "Content-Type")
    request.httpBody = try JSONSerialization.data(withJSONObject: fields)
    let (data, response) = try await fetchFile(request)
    if let fresh = response.value(forHTTPHeaderField: "set-auth-token"), !fresh.isEmpty { tokens.save(fresh) }
    let message = (try? JSONDecoder().decode(ErrorAnswer.self, from: data).error) ?? "Something went wrong. Try again."
    switch response.statusCode {
    case 200:
      guard let answer = try? JSONDecoder().decode(ServiceAnswer.self, from: data) else { throw APIError.unavailable }
      return Self.service(answer.service)
    case 404: return nil
    case 400, 409: throw APIError.refused(message)
    case 401: throw SessionVerdict.isJSON(response) ? signedOut() : APIError.unavailable
    case 403: throw PlanError.notAllowed
    default: throw APIError.unexpected(status: response.statusCode)
    }
  }

  /// Replaces the whole list of lines (the order and the assignments); nil when the service is gone.
  public func saveServiceItems(_ id: String, _ lines: [ServiceLine]) async throws -> Service? {
    if let problem = ServiceEditRules.problem(lines) { throw APIError.refused(problem) }
    return try await call { () async throws -> Service? in
      let body = Operations.SaveServiceItems.Input.Body.JsonPayload(items: ServiceEditRules.wire(lines))
      switch try await client.saveServiceItems(path: .init(serviceId: id), body: .json(body)) {
      case .ok(let r): return Self.service(try r.body.json.service)
      case .notFound: return nil
      case .badRequest(let r): throw APIError.refused(try r.body.json.error)
      case .unauthorized: throw signedOut()
      case .forbidden: throw PlanError.notAllowed
      case .conflict(let r): throw APIError.refused(try r.body.json.error)
      case .undocumented(let status, _): throw APIError.unexpected(status: status)
      }
    }
  }

  /// A text field as sent: trimmed, and nothing when empty (the server stores no text as null).
  private static func sent(_ text: String) -> String? {
    let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
    return trimmed.isEmpty ? nil : trimmed
  }
}

/// What a saved write leaves behind.
public struct ServiceWriteResult: Sendable {
  /// the service as the server now has it; nil when it is gone
  public let service: Service?
  /// the church the write was made for is still the one on screen (else nothing was saved, and nothing here is for the screen)
  public let current: Bool
  /// the next service after the write (nil when there is none); only meaningful when `current` and `nextKnown`
  public let next: Service?
  public let nextKnown: Bool
}

public enum ServiceWrite {
  /// Runs a write, then keeps the server's answer: the service's own saved copy, the list of services and the next service. All of it is
  /// saved under the church `scope` the write was made for, and only while `holds` says that church is still the one on screen (asked
  /// before the write's answer is kept, before each refreshing call and before each save), so a switch in between saves nothing under the new church.
  public static func run(
    _ api: WorshipHub, saved: SavedStore, scope: ChurchScope, today: String = WorshipHub.today(), holds: @Sendable () async -> Bool,
    _ work: @Sendable (WorshipHub) async throws -> Service?
  ) async throws -> ServiceWriteResult {
    let written = try await work(api)
    guard await holds() else { return ServiceWriteResult(service: written, current: false, next: nil, nextKnown: false) }
    if let written { await saved.save(written, for: scope.key(SavedKey.service(written.id))) }
    // (a service that is gone: its saved copy goes, below, with the lists)
    var next: Service?
    var nextKnown = false
    // the list and the next service follow the change; a failure here leaves the old copies (the write itself worked)
    if let list = try? await api.services(), await holds() { await saved.save(list, for: scope.key(SavedKey.services)) }
    if await holds() {
      var upcoming: Service?
      var answered = false
      do {
        upcoming = try await api.nextService(from: today)
        answered = true
      } catch {}
      if answered, await holds() {
        next = upcoming
        nextKnown = true
        if let upcoming {
          await saved.save(upcoming, for: scope.key(SavedKey.next))
          await saved.save(upcoming, for: scope.key(SavedKey.service(upcoming.id)))
        } else {
          await saved.remove(scope.key(SavedKey.next))
        }
      }
    }
    return ServiceWriteResult(service: written, current: await holds(), next: next, nextKnown: nextKnown)
  }
}
