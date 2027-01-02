import SwiftUI
import WorshipHubKit

/// A day as the API writes it ("2027-01-03") and as the date picker wants it.
private enum Day {
  static func date(_ text: String) -> Date? {
    let parts = text.split(separator: "-").compactMap { Int($0) }
    guard parts.count == 3 else { return nil }
    return Calendar.current.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))
  }
  static func text(_ date: Date) -> String {
    let c = Calendar.current.dateComponents([.year, .month, .day], from: date)
    return String(format: "%04d-%02d-%02d", c.year ?? 0, c.month ?? 0, c.day ?? 0)
  }
  static func time(_ text: String) -> Date? {
    let parts = text.split(separator: ":").compactMap { Int($0) }
    guard parts.count == 2 else { return nil }
    return Calendar.current.date(bySettingHour: parts[0], minute: parts[1], second: 0, of: Date())
  }
  static func timeText(_ date: Date) -> String {
    let c = Calendar.current.dateComponents([.hour, .minute], from: date)
    return String(format: "%02d:%02d", c.hour ?? 0, c.minute ?? 0)
  }
}

/// The note next to a disabled edit control while the phone has no connection.
struct OfflineEditNote: View {
  @Environment(AppModel.self) private var model
  var body: some View {
    if model.canPlanServices && model.offline {
      Text("You're offline.").font(.footnote).foregroundStyle(Theme.mutedForeground)
    }
  }
}

/// Add a service, or change a service's details (date, time, title, notes). `service` nil adds one.
struct ServiceDetailsSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  let service: Service?
  let onSaved: (Service) -> Void
  @State private var day = Date()
  @State private var hasTime = false
  @State private var time = Day.time("09:00") ?? Date()
  @State private var title = ""
  @State private var notes = ""
  @State private var started = false
  @State private var saving = false
  @State private var problem: String?
  @State private var asking = false

  private var details: ServiceDetails {
    ServiceDetails(date: Day.text(day), time: hasTime ? Day.timeText(time) : nil, title: title, notes: notes)
  }
  private var dirty: Bool {
    guard started else { return false }
    if let service { return !ServiceEditRules.patch(from: service, to: details).isEmpty }
    return true
  }
  var body: some View {
    NavigationStack {
      Form {
        Section {
          DatePicker("Date", selection: $day, displayedComponents: .date).frame(minHeight: 44)
          Toggle("Time", isOn: $hasTime).frame(minHeight: 44)
          if hasTime { DatePicker("At", selection: $time, displayedComponents: .hourAndMinute).frame(minHeight: 44) }
        }
        .themedRow()
        Section {
          TextField("Title", text: $title).frame(minHeight: 44)
          TextField("Notes", text: $notes, axis: .vertical).lineLimit(2...6).frame(minHeight: 44)
        }
        .themedRow()
        if let problem { Section { Text(problem).problemText() }.themedRow() }
      }
      .sheetForm()
      .navigationTitle(service == nil ? "Add Service" : "Edit Details")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { leave() }.disabled(saving).frame(minHeight: 44) }
        ToolbarItem(placement: .confirmationAction) {
          Button(saving ? "Saving…" : "Save") { Task { await save() } }.disabled(!dirty || saving || model.offline).frame(minHeight: 44)
        }
      }
      .confirmationDialog("Save your changes?", isPresented: $asking, titleVisibility: .visible) {
        Button("Save") { Task { await save() } }.disabled(model.offline)
        Button("Don't Save", role: .destructive) { if !saving { dismiss() } }
        Button("Cancel", role: .cancel) {}
      }
    }
    .interactiveDismissDisabled(dirty || saving)
    // offline the edit stays open, Save greyed, until the network is back
    .safeAreaInset(edge: .bottom) {
      if model.offline { Text("You're offline.").font(.footnote).foregroundStyle(Theme.mutedForeground).padding(.vertical, 8) }
    }
    .background(DismissAttempt { if !saving { leave() } })
    .task {
      guard !started else { return }
      if let service {
        let start = ServiceDetails(service)
        day = Day.date(start.date) ?? Date()
        if let at = start.time, let value = Day.time(at) {
          hasTime = true
          time = value
        }
        title = start.title
        notes = start.notes
      }
      started = true
    }
  }
  private func leave() {
    if dirty && service != nil { asking = true } else { dismiss() }
  }
  private func save() async {
    guard !saving else { return }
    saving = true
    problem = nil
    defer { saving = false }
    let edited = details
    if let problem = ServiceEditRules.problem(edited) {
      self.problem = problem
      return
    }
    do {
      let result: ServiceWriteResult
      if let service {
        let patch = ServiceEditRules.patch(from: service, to: edited)
        result = try await model.writeService { try await $0.updateService(service.id, patch) }
      } else {
        result = try await model.writeService { try await $0.createService(edited) }
      }
      guard let saved = result.service else {
        problem = "This service was deleted."
        return
      }
      dismiss()
      if result.current { onSaved(saved) }
    } catch {
      problem = error.actionMessage
    }
  }
}

/// The order of a service (songs, items, headers) and who serves, edited together and saved in one go.
struct ServiceLinesSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  let service: Service
  let onSaved: (Service) -> Void
  @State private var lines: [ServiceLine] = []
  @State private var initial: [ServiceLine] = []
  @State private var started = false
  @State private var saving = false
  @State private var problem: String?
  @State private var asking = false
  @State private var picking = false
  @State private var adding: ServiceItem.Kind?
  @State private var newTitle = ""
  @State private var editing: String?
  @State private var people: [ServicePerson] = []

  private var dirty: Bool { lines != initial }
  private var order: [ServiceLine] { lines.filter { $0.kind != .assignment } }
  private var assignments: [ServiceLine] { lines.filter { $0.kind == .assignment } }

  var body: some View {
    NavigationStack {
      List {
        if let problem { Text(problem).problemText().themedRow() }
        Section {
          ForEach(order) { row($0).themedRow() }
          Menu {
            Button("Song", systemImage: "music.note") { picking = true }
            Button("Item", systemImage: "text.alignleft") { ask(.item) }
            Button("Header", systemImage: "textformat") { ask(.header) }
          } label: {
            Label("Add to Order", systemImage: "plus")
          }
          .frame(minHeight: 44)
          .themedRow()
        } header: {
          ListHeader(title: "Order")
        }
        Section {
          ForEach(assignments) { row($0).themedRow() }
          Button("Add Assignment", systemImage: "plus") { ask(.assignment) }.frame(minHeight: 44).themedRow()
        } header: {
          ListHeader(title: "Who Serves")
        }
      }
      .groupedAppList()
      .navigationTitle("Edit Service")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { leave() }.disabled(saving).frame(minHeight: 44) }
        ToolbarItem(placement: .confirmationAction) {
          Button(saving ? "Saving…" : "Save") { Task { await save() } }.disabled(!dirty || saving || model.offline).frame(minHeight: 44)
        }
      }
      .confirmationDialog("Save your changes?", isPresented: $asking, titleVisibility: .visible) {
        Button("Save") { Task { await save() } }.disabled(model.offline)
        Button("Don't Save", role: .destructive) { if !saving { dismiss() } }
        Button("Cancel", role: .cancel) {}
      }
      .alert(
        adding == .assignment ? "New Assignment" : adding == .header ? "New Header" : "New Item",
        isPresented: Binding(get: { adding != nil }, set: { if !$0 { adding = nil } })
      ) {
        TextField("Name", text: $newTitle)
        Button("Add") { addTyped() }
        Button("Cancel", role: .cancel) {}
      }
      .sheet(isPresented: $picking) {
        SongPickerSheet(used: Set(lines.compactMap(\.songId))) { song in
          lines = ServiceEditRules.adding(ServiceEditRules.newLine(kind: .song, song: song), to: lines)
        }
        .themedSheet()
      }
      .sheet(isPresented: Binding(get: { editing != nil }, set: { if !$0 { editing = nil } })) {
        if let id = editing, let index = lines.firstIndex(where: { $0.id == id }) {
          LineEditSheet(line: $lines[index], lines: $lines, people: people).themedSheet()
        }
      }
    }
    .interactiveDismissDisabled(dirty || saving)
    // offline the edit stays open, Save greyed, until the network is back
    .safeAreaInset(edge: .bottom) {
      if model.offline { Text("You're offline.").font(.footnote).foregroundStyle(Theme.mutedForeground).padding(.vertical, 8) }
    }
    .background(DismissAttempt { if !saving { leave() } })
    .task {
      guard !started else { return }
      started = true
      let start = ServiceEditRules.lines(of: service) ?? []
      initial = start
      lines = start
      // who can be picked: members of the church by name (online only; a typed name works without)
      people = (try? await model.api.servicePeople()) ?? []
    }
  }

  private func ask(_ kind: ServiceItem.Kind) {
    newTitle = ""
    adding = kind
  }
  private func addTyped() {
    guard let kind = adding else { return }
    let title = newTitle.trimmingCharacters(in: .whitespacesAndNewlines)
    adding = nil
    guard !title.isEmpty else { return }
    let line = ServiceEditRules.newLine(kind: kind, title: title)
    lines = ServiceEditRules.adding(line, to: lines)
    if kind == .assignment { editing = line.id }
  }

  @ViewBuilder private func row(_ line: ServiceLine) -> some View {
    HStack(spacing: 4) {
      Button {
        editing = line.id
      } label: {
        VStack(alignment: .leading, spacing: 2) {
          Text(line.title.isEmpty ? "Untitled" : line.title)
            .font(line.kind == .header ? .subheadline.weight(.semibold) : .body)
            .foregroundStyle(line.archived ? Theme.mutedForeground : Theme.foreground)
          if let detail = detail(line) { Text(detail).font(.subheadline).foregroundStyle(Theme.mutedForeground).lineLimit(2) }
        }
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        .contentShape(Rectangle())
      }
      .buttonStyle(.plain)
      Button { lines = ServiceEditRules.move(lines, id: line.id, by: -1) } label: { Image(systemName: "chevron.up").frame(width: 44, height: 44) }
        .buttonStyle(.plain)
        .foregroundStyle(Theme.highlight)
        .accessibilityLabel("Move Up")
      Button { lines = ServiceEditRules.move(lines, id: line.id, by: 1) } label: { Image(systemName: "chevron.down").frame(width: 44, height: 44) }
        .buttonStyle(.plain)
        .foregroundStyle(Theme.highlight)
        .accessibilityLabel("Move Down")
    }
    .swipeActions {
      Button("Remove", role: .destructive) { lines = ServiceEditRules.remove(lines, id: line.id) }
    }
  }

  private func detail(_ line: ServiceLine) -> String? {
    let text: String
    switch line.kind {
    case .song: text = [line.key.isEmpty ? line.songKey : line.key, line.notes.isEmpty ? nil : line.notes].compactMap { $0 }.joined(separator: " · ")
    case .assignment: text = line.people.isEmpty ? "Nobody yet" : line.people.map(\.name).joined(separator: ", ")
    case .item: text = line.notes
    case .header: text = ""
    }
    return text.isEmpty ? nil : text
  }

  private func leave() {
    if dirty { asking = true } else { dismiss() }
  }
  private func save() async {
    guard !saving else { return }
    saving = true
    problem = nil
    defer { saving = false }
    if let problem = ServiceEditRules.problem(lines) {
      self.problem = problem
      return
    }
    let draft = lines
    do {
      let result = try await model.writeService { try await $0.saveServiceItems(service.id, draft) }
      guard let saved = result.service else {
        problem = "This service was deleted."
        return
      }
      dismiss()
      if result.current { onSaved(saved) }
    } catch {
      problem = error.actionMessage
    }
  }
}

/// Pick a song of the church for the order.
private struct SongPickerSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  let used: Set<String>
  let pick: (Song) -> Void
  @State private var search = ""
  private var songs: [Song] {
    let all = model.songs.filter { !$0.isOnDevice }
    let text = search.trimmingCharacters(in: .whitespacesAndNewlines)
    return text.isEmpty ? all : all.filter { $0.title.localizedCaseInsensitiveContains(text) || ($0.artist ?? "").localizedCaseInsensitiveContains(text) }
  }
  var body: some View {
    NavigationStack {
      List(songs) { song in
        Button {
          pick(song)
          dismiss()
        } label: {
          HStack {
            VStack(alignment: .leading, spacing: 2) {
              Text(song.title).foregroundStyle(Theme.foreground)
              if let artist = song.artist { Text(artist).font(.subheadline).foregroundStyle(Theme.mutedForeground) }
            }
            Spacer()
            if used.contains(song.id) { Image(systemName: "checkmark").foregroundStyle(Theme.highlight) }
            if let key = song.key { Text(key).font(.subheadline.monospaced()).foregroundStyle(Theme.mutedForeground) }
          }
          .frame(minHeight: 44)
        }
        .listRowBackground(Color.clear)
      }
      .sheetList()
      .searchable(text: $search)
      .navigationTitle("Add Song")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.frame(minHeight: 44) } }
    }
  }
}

/// One line: its name (a song's is the song's), key, notes, and for an assignment who serves.
private struct LineEditSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Binding var line: ServiceLine
  @Binding var lines: [ServiceLine]
  let people: [ServicePerson]
  @State private var guest = ""
  private var suggestions: [String] { ServiceEditRules.suggestions(used: lines.filter { $0.kind == .assignment }.map(\.title)) }

  var body: some View {
    NavigationStack {
      Form {
        Section {
          if line.kind != .song || line.songId == nil {
            TextField("Name", text: $line.title).frame(minHeight: 44)
          } else {
            Text(line.title).frame(minHeight: 44)
          }
          if line.kind == .song {
            TextField(line.songKey.map { "Key (\($0))" } ?? "Key", text: $line.key)
              .textInputAutocapitalization(.characters)
              .autocorrectionDisabled()
              .frame(minHeight: 44)
          }
          if line.kind != .header { TextField("Notes", text: $line.notes, axis: .vertical).lineLimit(1...6).frame(minHeight: 44) }
        }
        .themedRow()
        if line.kind == .assignment { servers }
        Section {
          Button("Remove", role: .destructive) {
            let id = line.id
            dismiss()
            lines = ServiceEditRules.remove(lines, id: id)
          }
          .frame(minHeight: 44)
        }
        .themedRow()
      }
      .sheetForm()
      .navigationTitle(line.kind == .assignment ? "Assignment" : line.kind == .song ? "Song" : line.kind == .header ? "Header" : "Item")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() }.frame(minHeight: 44) } }
    }
  }

  @ViewBuilder private var servers: some View {
    if !suggestions.isEmpty {
      Section {
        ScrollView(.horizontal, showsIndicators: false) {
          HStack {
            ForEach(suggestions, id: \.self) { name in
              Button(name) { line.title = name }.buttonStyle(.bordered).frame(minHeight: 44)
            }
          }
        }
      } header: {
        ListHeader(title: "Places")
      }
      .themedRow()
    }
    Section {
      ForEach(Array(line.people.enumerated()), id: \.offset) { index, person in
        HStack {
          Text(person.name)
          Spacer()
          Button {
            line.people.remove(at: index)
          } label: {
            Image(systemName: "minus.circle").frame(width: 44, height: 44)
          }
          .buttonStyle(.plain)
          .accessibilityLabel("Remove \(person.name)")
        }
        .frame(minHeight: 44)
      }
      if line.people.count < ServiceEditRules.peopleMax {
        Menu {
          ForEach(people.filter { member in !line.people.contains { $0.userId == member.id } }) { member in
            Button(member.name) { line.people = ServiceEditRules.adding(ServiceLinePerson(userId: member.id, name: member.name), to: line.people) }
          }
        } label: {
          Label("Add Member", systemImage: "person.badge.plus")
        }
        .disabled(people.isEmpty)
        .frame(minHeight: 44)
        HStack {
          TextField("Someone else", text: $guest).frame(minHeight: 44)
          Button("Add") {
            line.people = ServiceEditRules.adding(ServiceLinePerson(userId: nil, name: guest), to: line.people)
            guest = ""
          }
          .disabled(guest.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
          .frame(minHeight: 44)
        }
      }
    } header: {
      ListHeader(title: "People", value: "\(line.people.count) of \(ServiceEditRules.peopleMax)")
    }
    .themedRow()
  }
}
