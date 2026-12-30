import SwiftUI
import WorshipHubKit
import WorshipHubMusic

/// The church's services: what is coming, then what has been.
struct ServicesView: View {
  @Environment(AppModel.self) private var model
  @State private var services: [ServiceSummary] = []
  @State private var loading = true
  @State private var problem: String?

  private var today: String { WorshipHub.today() }
  private var upcoming: [ServiceSummary] { services.filter { $0.date >= today }.sorted { ($0.date, $0.time ?? "") < ($1.date, $1.time ?? "") } }
  private var past: [ServiceSummary] { services.filter { $0.date < today } }

  var body: some View {
    NavigationStack {
      List {
        if !upcoming.isEmpty {
          Section("Coming Up") { ForEach(upcoming) { row($0).themedRow() } }
        }
        if !past.isEmpty {
          Section("Earlier") { ForEach(past) { row($0).themedRow() } }
        }
      }
      .appList()
      .overlay {
        if services.isEmpty {
          if loading {
            ProgressView().tint(Theme.highlight)
          } else if let problem {
            ContentUnavailableView {
              Label("Can't Load Services", systemImage: "wifi.exclamationmark")
            } description: {
              Text(problem)
            } actions: {
              Button("Try Again") { Task { await load() } }
            }
          } else {
            ContentUnavailableView("No Services Yet", systemImage: "calendar")
          }
        }
      }
      .refreshable { await load() }
      .navigationTitle("Services")
      .navigationDestination(for: String.self) { ServiceView(serviceId: $0) }
      .task { await load() }
    }
  }

  private func row(_ s: ServiceSummary) -> some View {
    NavigationLink(value: s.id) {
      VStack(alignment: .leading, spacing: 2) {
        Text(ServiceText.name(title: s.title, date: s.date))
        Text([ServiceText.when(date: s.date, time: s.time), s.songs == 1 ? "1 song" : "\(s.songs) songs"].joined(separator: " · "))
          .font(.subheadline)
          .foregroundStyle(Theme.mutedForeground)
      }
    }
  }

  private func load() async {
    loading = true
    defer { loading = false }
    if services.isEmpty, let kept = await model.savedValue([ServiceSummary].self, "services") { services = kept }
    do {
      services = try await model.fresh("services") { try await model.api.services() }
      problem = nil
    } catch {
      // offline with a saved list: show it, quietly
      problem = error.isOffline && !services.isEmpty ? nil : error.message
    }
  }
}

/// One service: its order (songs in the key it plays them), and who serves.
struct ServiceView: View {
  @Environment(AppModel.self) private var model
  let serviceId: String
  @State private var service: Service?
  @State private var problem: String?

  var body: some View {
    List {
      if let service {
        if let notes = service.notes, !notes.isEmpty { Section { Text(notes).themedRow() } }
        Section("Order") {
          ForEach(service.order) { item in line(item).themedRow() }
        }
        if !service.assignments.isEmpty {
          Section("Who Serves") {
            ForEach(service.assignments) { item in
              LabeledContent(item.title, value: item.people.isEmpty ? "Nobody yet" : item.people.joined(separator: ", ")).themedRow()
            }
          }
        }
      }
    }
    .appList()
    .overlay {
      if service == nil {
        if let problem {
          ContentUnavailableView {
            Label("Can't Load the Service", systemImage: "wifi.exclamationmark")
          } description: {
            Text(problem)
          } actions: {
            Button("Try Again") { Task { await load() } }
          }
        } else {
          ProgressView().tint(Theme.highlight)
        }
      }
    }
    .navigationTitle(service.map { ServiceText.name(title: $0.title, date: $0.date) } ?? "Service")
    .navigationBarTitleDisplayMode(.inline)
    .refreshable { await load() }
    .task { await load() }
  }

  @ViewBuilder private func line(_ item: ServiceItem) -> some View {
    switch item.kind {
    case .header:
      Text(item.title).font(.subheadline.weight(.semibold)).foregroundStyle(Theme.mutedForeground).textCase(.uppercase)
    case .song:
      if let song = model.songs.first(where: { $0.id == item.songId }), !item.archived {
        NavigationLink {
          SongDetailView(song: song, serviceShift: Chords.serviceShift(songKey: item.songKey, serviceKey: item.key))
        } label: {
          songLabel(item)
        }
      } else {
        songLabel(item).foregroundStyle(Theme.mutedForeground)
      }
    case .item, .assignment:
      VStack(alignment: .leading, spacing: 2) {
        Text(item.title)
        if let notes = item.notes, !notes.isEmpty { Text(notes).font(.subheadline).foregroundStyle(Theme.mutedForeground) }
      }
    }
  }

  private func songLabel(_ item: ServiceItem) -> some View {
    HStack {
      VStack(alignment: .leading, spacing: 2) {
        Text(item.title)
        if let notes = item.notes, !notes.isEmpty { Text(notes).font(.subheadline).foregroundStyle(Theme.mutedForeground).lineLimit(2) }
      }
      Spacer()
      if let key = item.key ?? item.songKey { Text(key).font(.subheadline.monospaced()).foregroundStyle(Theme.mutedForeground) }
    }
  }

  private func load() async {
    let name = "service/\(serviceId)"
    if service == nil { service = await model.savedValue(Service.self, name) }
    do {
      if let found = try await model.api.service(serviceId) {
        service = try await model.fresh(name) { found }
        problem = nil
      } else {
        service = nil
        await model.saved.remove(model.savedKey(name))
        problem = "This service was deleted."
      }
    } catch {
      problem = error.isOffline && service != nil ? nil : error.message
    }
  }
}

/// How a service is named and dated on screen.
enum ServiceText {
  private static func date(_ text: String) -> Date? {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .current
    let parts = text.split(separator: "-").compactMap { Int($0) }
    guard parts.count == 3 else { return nil }
    return calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))
  }

  /// Its title, or the day: "Sunday, Jan 3".
  static func name(title: String?, date text: String) -> String {
    if let title, !title.isEmpty { return title }
    return date(text)?.formatted(.dateTime.weekday(.wide).month(.abbreviated).day()) ?? text
  }

  /// "Sun, Jan 3, 2027 · 9:30 AM"
  static func when(date text: String, time: String?) -> String {
    let day = date(text)?.formatted(.dateTime.weekday(.abbreviated).month(.abbreviated).day().year()) ?? text
    guard let time, let hm = Optional(time.split(separator: ":").compactMap { Int($0) }), hm.count == 2,
      let at = Calendar.current.date(bySettingHour: hm[0], minute: hm[1], second: 0, of: Date())
    else { return day }
    return "\(day) · \(at.formatted(date: .omitted, time: .shortened))"
  }
}
