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
        Section { TabHeader(title: "Services") }
        if !upcoming.isEmpty {
          Section { ForEach(upcoming) { row($0).themedRow() } } header: { ListHeader(title: "Coming Up") }
        }
        if !past.isEmpty {
          Section { ForEach(past) { row($0).themedRow() } } header: { ListHeader(title: "Earlier") }
        }
      }
      .appList()
      .safeAreaInset(edge: .top) { OfflinePill() }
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
      .modifier(TabChrome(title: "Services"))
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
    let scope = model.churchScope
    if services.isEmpty, let kept = await model.savedValue([ServiceSummary].self, SavedKey.services), model.holds(scope) { services = kept }
    do {
      let found = try await model.fresh(SavedKey.services, scope: scope) { try await model.api.services() }
      // the church was switched while this was loading: its answer is not this screen's
      guard model.holds(scope) else { return }
      services = found
      problem = nil
      model.noteReachable()
    } catch {
      guard model.holds(scope) else { return }
      if OfflineSwitch.wasRemoved(error) {
        await model.noteRemoved(scope)
        return
      }
      model.noteFailure(error)
      // offline with a saved copy (even an empty list): show it, quietly
      let hasSaved = await model.hasSaved(SavedKey.services, scope: scope)
      guard model.holds(scope) else { return }
      problem = error.isUnreachable && hasSaved ? nil : error.message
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
        if let notes = service.notes, !notes.isEmpty { Section { Text(notes).themedRow() } header: { ListHeader(title: "Notes") } }
        Section {
          ForEach(service.order) { item in line(item).themedRow() }
        } header: {
          ListHeader(title: "Order")
        }
        if !service.assignments.isEmpty {
          Section {
            ForEach(service.assignments) { item in
              LabeledContent(item.title, value: item.people.isEmpty ? "Nobody yet" : item.people.joined(separator: ", ")).themedRow()
            }
          } header: {
            ListHeader(title: "Who Serves")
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
    let name = SavedKey.service(serviceId)
    let scope = model.churchScope
    if service == nil, let kept = await model.savedValue(Service.self, name), model.holds(scope) { service = kept }
    do {
      let answer = try await model.api.service(serviceId)
      guard model.holds(scope) else { return }
      if let found = answer {
        service = try await model.fresh(name, scope: scope) { found }
        problem = nil
      } else {
        service = nil
        await model.removeSaved(name, scope: scope)
        problem = "This service was deleted."
      }
    } catch {
      guard model.holds(scope) else { return }
      if OfflineSwitch.wasRemoved(error) {
        await model.noteRemoved(scope)
        return
      }
      model.noteFailure(error)
      problem = error.isUnreachable && service != nil ? nil : error.message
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
