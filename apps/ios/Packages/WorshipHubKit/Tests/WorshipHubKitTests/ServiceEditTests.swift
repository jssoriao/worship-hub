import Foundation
import HTTPTypes
import Testing

@testable import WorshipHubKit

private let base = URL(string: "https://x.test")!
private func hub(_ respond: @escaping @Sendable (HTTPRequest) -> FakeServer.Answer) -> (WorshipHub, FakeServer) {
  let server = FakeServer(respond)
  return (WorshipHub(baseURL: base, tokens: MemoryTokenStore("t"), transport: server, fetchFile: { try await server.fetch($0) }), server)
}

private let serviceJSON = """
  {"service":{"id":"service_aaaaaaaaaaaaaaaaaaaaaaaa","date":"2027-01-03","time":"09:30","title":"Sample Service","notes":null,"items":[
    {"id":"item_1","kind":"song","songId":"song_aaaaaaaaaaaaaaaaaaaaaaaa","title":"Sample Song","key":"A","songKey":"G","archived":false,"notes":"Slow","links":[{"url":"https://example.com/a","label":"Chart"}],"people":[]},
    {"id":"item_2","kind":"header","songId":null,"title":"Response","key":null,"songKey":null,"archived":false,"notes":null,"links":[],"people":[]},
    {"id":"item_3","kind":"song","songId":"song_bbbbbbbbbbbbbbbbbbbbbbbb","title":"Old Song","key":null,"songKey":"C","archived":true,"notes":null,"links":[],"people":[]},
    {"id":"item_4","kind":"assignment","songId":null,"title":"Lead Vocals","key":null,"songKey":null,"archived":false,"notes":"On time","links":[],"people":[{"userId":"user_a","name":"Ann"},{"userId":null,"name":"Guest"}]}
  ]}}
  """

private func sample() async throws -> Service {
  let (api, _) = hub { _ in (200, serviceJSON, [:]) }
  return try #require(try await api.service("service_aaaaaaaaaaaaaaaaaaaaaaaa"))
}

private func json(_ text: String) throws -> [String: Any] {
  try #require(JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any])
}

@Suite struct ServiceEditRulesTests {
  @Test func detailsNeedARealDateAndATimeAndShortTexts() {
    var details = ServiceDetails(date: "2027-01-03", time: "09:30", title: "Sample", notes: "")
    #expect(ServiceEditRules.problem(details) == nil)
    details.date = "2027-02-30"
    #expect(ServiceEditRules.problem(details) != nil)
    details.date = "2027-1-3"
    #expect(ServiceEditRules.problem(details) != nil)
    details.date = "2027-01-03"
    details.time = "24:00"
    #expect(ServiceEditRules.problem(details) != nil)
    details.time = nil
    #expect(ServiceEditRules.problem(details) == nil)
    details.title = String(repeating: "a", count: 121)
    #expect(ServiceEditRules.problem(details) != nil)
    details.title = ""
    details.notes = String(repeating: "a", count: 1001)
    #expect(ServiceEditRules.problem(details) != nil)
  }

  @Test func aPatchHoldsOnlyWhatChanged() async throws {
    let service = try await sample()
    var details = ServiceDetails(service)
    #expect(ServiceEditRules.patch(from: service, to: details).isEmpty)
    details.title = "  New name "
    #expect(ServiceEditRules.patch(from: service, to: details) == ServicePatch(title: "New name"))
    details.time = nil
    #expect(ServiceEditRules.patch(from: service, to: details).time == .some(nil))
    details.notes = "   "
    #expect(ServiceEditRules.patch(from: service, to: details).notes == nil)
  }

  @Test func suggestionsHideNamesInUseWhateverTheSpacingAndCase() {
    let left = ServiceEditRules.suggestions(used: ["lead   vocals", " Drums "])
    #expect(!left.contains("Lead Vocals") && !left.contains("Drums"))
    #expect(left.count == ServiceEditRules.defaultAssignments.count - 2)
    #expect(ServiceEditRules.defaultAssignments.count == 13)
  }

  @Test func anAssignmentTakesEightPeopleAndNoOneTwice() {
    var people: [ServiceLinePerson] = []
    for n in 0..<10 { people = ServiceEditRules.adding(ServiceLinePerson(userId: "user_\(n)", name: "P\(n)"), to: people) }
    #expect(people.count == ServiceEditRules.peopleMax)
    let one = ServiceEditRules.adding(ServiceLinePerson(userId: "user_1", name: "Other"), to: Array(people.prefix(2)))
    #expect(one.count == 2)
    var guests = ServiceEditRules.adding(ServiceLinePerson(userId: nil, name: "  Guest "), to: [])
    guests = ServiceEditRules.adding(ServiceLinePerson(userId: nil, name: "guest"), to: guests)
    guests = ServiceEditRules.adding(ServiceLinePerson(userId: nil, name: "   "), to: guests)
    #expect(guests == [ServiceLinePerson(userId: nil, name: "Guest")])
  }

  @Test func movingStaysInsideTheOrderOrTheAssignments() async throws {
    let lines = try #require(ServiceEditRules.lines(of: try await sample()))
    // the order is item_1, item_2, item_3; the assignment stays last
    let down = ServiceEditRules.move(lines, id: "item_1", by: 1)
    #expect(down.map(\.id) == ["item_2", "item_1", "item_3", "item_4"])
    #expect(ServiceEditRules.move(lines, id: "item_1", by: -1) == lines)
    #expect(ServiceEditRules.move(lines, id: "item_3", by: 1) == lines)
    #expect(ServiceEditRules.move(lines, id: "item_4", by: -1) == lines)
    let added = ServiceEditRules.adding(ServiceEditRules.newLine(kind: .item, title: "Prayer"), to: lines)
    #expect(added.map(\.kind) == [.song, .header, .song, .item, .assignment])
    #expect(ServiceEditRules.remove(lines, id: "item_2").count == 3)
  }

  @Test func theListNeedsNamesAndStaysUnderTheLimits() async throws {
    var lines = try #require(ServiceEditRules.lines(of: try await sample()))
    #expect(ServiceEditRules.problem(lines) == nil)
    lines.append(ServiceEditRules.newLine(kind: .item, title: "  "))
    #expect(ServiceEditRules.problem(lines) != nil)
    lines.removeLast()
    lines[0].key = String(repeating: "x", count: 13)
    #expect(ServiceEditRules.problem(lines) != nil)
    lines[0].key = "A"
    lines.append(lines[0])
    #expect(ServiceEditRules.problem(lines) == "The same line is listed twice.")
    let long = (0..<101).map { _ in ServiceEditRules.newLine(kind: .item, title: "x") }
    #expect(ServiceEditRules.problem(long) != nil)
  }

  @Test func aCopySavedBeforeIdsWereKeptIsNotEditedFrom() async throws {
    let old = """
      {"id":"service_a","date":"2027-01-03","time":null,"title":null,"notes":null,"items":[
      {"id":"item_4","kind":"assignment","songId":null,"title":"Drums","key":null,"songKey":null,"archived":false,"notes":null,"links":[],"people":["Ann"]},
      {"id":"item_5","kind":"item","songId":null,"title":"Prayer","key":null,"songKey":null,"archived":false,"notes":null,"links":[],"people":[]}]}
      """
    // decodes (no peopleIds in it), but an editor must not start from it
    let service = try JSONDecoder().decode(Service.self, from: Data(old.utf8))
    #expect(service.items[0].peopleIds == nil && service.items[0].people == ["Ann"])
    #expect(ServiceEditRules.lines(of: service) == nil)
  }
}

extension ServicePatch {
  fileprivate init(title: String) { self.init(date: nil, time: nil, title: title, notes: nil) }
}

@Suite struct ServiceEditCalls {
  @Test func thePermissionIsAskedOfTheServerAndAnswersTrueOrFalse() async throws {
    let (yes, server) = hub { _ in (200, #"{"success":true}"#, [:]) }
    #expect(try await yes.canPlanServices())
    #expect(server.requests.first?.path == "/api/auth/organization/has-permission")
    #expect(server.requests.first?.method == .post)
    let sent = try json(server.bodies[0])
    #expect((sent["permissions"] as? [String: [String]]) == ["service": ["plan"]])
    let (no, _) = hub { _ in (200, #"{"success":false}"#, [:]) }
    #expect(try await no.canPlanServices() == false)
    let (refused, _) = hub { _ in (403, #"{"message":"no"}"#, [:]) }
    #expect(try await refused.canPlanServices() == false)
  }

  @Test func savingTheListSendsEveryLineAsItWas() async throws {
    let service = try await sample()
    let lines = try #require(ServiceEditRules.lines(of: service))
    let (api, server) = hub { _ in (200, serviceJSON, [:]) }
    let saved = try #require(try await api.saveServiceItems(service.id, lines))
    #expect(saved == service)
    #expect(server.requests.first?.method == .put)
    #expect(server.requests.first?.path == "/api/church/services/\(service.id)/items")
    let items = try #require(try json(server.bodies[0])["items"] as? [[String: Any]])
    #expect(items.map { $0["id"] as? String } == ["item_1", "item_2", "item_3", "item_4"])
    #expect(items[0]["songId"] as? String == "song_aaaaaaaaaaaaaaaaaaaaaaaa" && items[0]["key"] as? String == "A" && items[0]["notes"] as? String == "Slow")
    #expect((items[0]["links"] as? [[String: String]]) == [["url": "https://example.com/a", "label": "Chart"]])
    #expect(items[0]["title"] == nil)
    #expect(items[1]["kind"] as? String == "header" && items[1]["title"] as? String == "Response" && items[1]["key"] == nil)
    // the archived song's line keeps its song
    #expect(items[2]["songId"] as? String == "song_bbbbbbbbbbbbbbbbbbbbbbbb")
    let people = try #require(items[3]["people"] as? [[String: Any]])
    #expect(people.count == 2 && people[0]["userId"] as? String == "user_a" && people[0]["name"] == nil)
    #expect(people[1]["userId"] == nil && people[1]["name"] as? String == "Guest")
    #expect(items[3]["key"] == nil && (items[3]["links"] as? [Any])?.isEmpty == true)
  }

  @Test func aNewSongLineAndAnEmptyKeyAreSentRight() async throws {
    let song = Song(id: "song_cccccccccccccccccccccccc", title: "Made Up", artist: nil, key: "D", bpm: nil, meter: nil, hasStems: false)
    var line = ServiceEditRules.newLine(kind: .song, song: song)
    line.key = "  "
    let (api, server) = hub { _ in (200, serviceJSON, [:]) }
    _ = try await api.saveServiceItems("service_aaaaaaaaaaaaaaaaaaaaaaaa", [line])
    let item = try #require((try json(server.bodies[0])["items"] as? [[String: Any]])?.first)
    #expect(item["id"] == nil && item["songId"] as? String == song.id && item["key"] == nil && item["title"] == nil)
  }

  @Test func theServersWordsComeBackAndAPermissionRefusalIsItsOwnError() async throws {
    let (clash, _) = hub { _ in (409, #"{"error":"There is already a service at that date and time"}"#, [:]) }
    let details = ServiceDetails(date: "2027-01-03", time: "09:30", title: "", notes: "")
    await #expect(throws: APIError.refused("There is already a service at that date and time")) { try await clash.createService(details) }
    let (no, _) = hub { _ in (403, #"{"error":"no"}"#, [:]) }
    await #expect(throws: PlanError.notAllowed) { try await no.createService(details) }
    await #expect(throws: PlanError.notAllowed) { try await no.saveServiceItems("service_a", []) }
    await #expect(throws: PlanError.notAllowed) { try await no.updateService("service_a", ServicePatch(title: "x")) }
    await #expect(throws: PlanError.notAllowed) { try await no.servicePeople() }
    let (gone, _) = hub { _ in (404, #"{"error":"not found"}"#, [:]) }
    #expect(try await gone.saveServiceItems("service_a", []) == nil)
    #expect(try await gone.updateService("service_a", ServicePatch(title: "x")) == nil)
    let (bad, _) = hub { _ in (400, #"{"error":"Give every line a name or a song"}"#, [:]) }
    await #expect(throws: APIError.refused("Give every line a name or a song")) { try await bad.saveServiceItems("service_a", []) }
  }

  @Test func creatingSendsTheDetailsAndNoEmptyTexts() async throws {
    let (api, server) = hub { _ in (201, serviceJSON, [:]) }
    let made = try await api.createService(ServiceDetails(date: "2027-01-03", time: nil, title: " Sample ", notes: " "))
    #expect(made.id == "service_aaaaaaaaaaaaaaaaaaaaaaaa")
    #expect(server.requests.first?.method == .post && server.requests.first?.path == "/api/church/services")
    let sent = try json(server.bodies[0])
    #expect(sent["date"] as? String == "2027-01-03" && sent["title"] as? String == "Sample")
    #expect(sent["notes"] == nil && sent["time"] == nil)
  }

  @Test func updatingSendsOnlyTheChangedFieldsAndCanRemoveTheTime() async throws {
    let (api, server) = hub { _ in (200, serviceJSON, [:]) }
    _ = try await api.updateService("service_a", ServicePatch(date: nil, time: .some("10:00"), title: nil, notes: ""))
    #expect(server.requests[0].method == .patch && server.requests[0].path == "/api/church/services/service_a")
    let sent = try json(server.bodies[0])
    #expect(sent["time"] as? String == "10:00" && sent["notes"] as? String == "" && sent["title"] == nil && sent["date"] == nil)
    _ = try await api.updateService("service_a", ServicePatch(date: nil, time: .some(nil), title: nil, notes: nil))
    let cleared = try json(server.bodies[1])
    #expect(cleared["time"] is NSNull && cleared.count == 1)
    #expect(server.requests[1].method == .patch && server.requests[1].headerFields[.authorization] == "Bearer t")
  }

  @Test func thePeopleListComesByNameOnly() async throws {
    let (api, server) = hub { _ in (200, #"{"people":[{"id":"user_a","name":"Ann"}]}"#, [:]) }
    #expect(try await api.servicePeople() == [ServicePerson(id: "user_a", name: "Ann")])
    #expect(server.requests.first?.path == "/api/church/services/people")
  }
}

private func answers(_ request: HTTPRequest) -> FakeServer.Answer {
  if request.path == "/api/church/services" {
    return (200, #"{"services":[{"id":"service_aaaaaaaaaaaaaaaaaaaaaaaa","date":"2027-01-03","time":"09:30","title":"Sample Service","notes":null,"songs":2}]}"#, [:])
  }
  return (200, serviceJSON, [:])
}

@Suite struct ServiceWrites {
  @Test func theAnswerIsKeptUnderTheChurchTheWriteWasMadeFor() async throws {
    let (api, _) = hub { answers($0) }
    let store = SavedStore(root: tempDir())
    let scope = ChurchScope(church: "org_a", token: LibraryToken())
    let result = try await ServiceWrite.run(api, saved: store, scope: scope, today: "2027-01-01", holds: { true }) { try await $0.saveServiceItems("service_aaaaaaaaaaaaaaaaaaaaaaaa", []) }
    #expect(result.current && result.nextKnown && result.next?.id == "service_aaaaaaaaaaaaaaaaaaaaaaaa")
    #expect(await store.value(Service.self, "org_a/service/service_aaaaaaaaaaaaaaaaaaaaaaaa") != nil)
    #expect(await store.value(Service.self, "org_a/next") != nil)
    #expect(await store.value([ServiceSummary].self, "org_a/services")?.count == 1)
  }

  @Test func aWriteAnsweredAfterAChurchSwitchSavesNothingUnderTheNewChurch() async throws {
    let (api, server) = hub { answers($0) }
    let store = SavedStore(root: tempDir())
    let scope = ChurchScope(church: "org_a", token: LibraryToken())
    // the person switched to church B while the request was in flight: the church on screen is no longer the scope's
    let result = try await ServiceWrite.run(api, saved: store, scope: scope, holds: { false }) { try await $0.saveServiceItems("service_aaaaaaaaaaaaaaaaaaaaaaaa", []) }
    #expect(!result.current && !result.nextKnown)
    for key in ["org_a/service/service_aaaaaaaaaaaaaaaaaaaaaaaa", "org_a/next", "org_b/next", "org_b/service/service_aaaaaaaaaaaaaaaaaaaaaaaa"] {
      #expect(await store.entry(key) == nil)
    }
    #expect(await store.entry("org_a/services") == nil)
    #expect(await store.entry("org_b/services") == nil)
    // and nothing else was asked of the server for the church now on screen
    #expect(server.requests.count == 1)
  }

  @Test func aSwitchDuringTheRefreshStopsTheSaving() async throws {
    let (api, _) = hub { answers($0) }
    let store = SavedStore(root: tempDir())
    let scope = ChurchScope(church: "org_a", token: LibraryToken())
    let asked = Counter()
    // holds for the answer and the list, then the church changes
    let result = try await ServiceWrite.run(api, saved: store, scope: scope, holds: { await asked.next() < 3 }) { try await $0.saveServiceItems("service_aaaaaaaaaaaaaaaaaaaaaaaa", []) }
    #expect(!result.current && !result.nextKnown)
    #expect(await store.entry("org_a/next") == nil)
  }

  @Test func oldSavedServicesStillDecode() throws {
    let old = #"{"id":"s","date":"2027-01-03","time":null,"title":null,"notes":null,"items":[{"id":"i","kind":"assignment","songId":null,"title":"Audio","key":null,"songKey":null,"archived":false,"notes":null,"links":[],"people":["Ann"]}]}"#
    let service = try JSONDecoder().decode(Service.self, from: Data(old.utf8))
    #expect(service.assignments.first?.people == ["Ann"] && service.assignments.first?.peopleIds == nil)
    // a copy saved now keeps the ids
    let again = try JSONDecoder().decode(Service.self, from: JSONEncoder().encode(service))
    #expect(again == service)
  }
}

/// Counts how many times it was asked.
private actor Counter {
  private var count = 0
  func next() -> Int {
    count += 1
    return count
  }
}
