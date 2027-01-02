import SwiftUI
import WorshipHubKit
import WorshipHubTheme
/// The account button's sheet: the account, the libraries, the settings and Sign Out, as titled groups (the same look as Storage).
/// A choice closes the sheet first, then runs, so its own question ("Stop playing…?", sign-in) can show.
struct AccountSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(ThemeSetting.self) private var theme
  @Environment(\.dismiss) private var dismiss
  /// from this many churches the list shortens to the open one, the 2 used last and "All Churches…"
  static let longList = 5
  private var shown: [Church] {
    let all = model.churches
    guard all.count >= Self.longList else { return all }
    let open = model.showingDevice ? nil : model.activeChurch?.id
    let recent = RecentChurches.ids.filter { id in id != open && all.contains { $0.id == id } }.prefix(2)
    let keep = Set([open].compactMap { $0 } + recent)
    return all.filter { keep.contains($0.id) }
  }
  var body: some View {
    NavigationStack {
      List {
        Section {
          if let account = model.account {
            VStack(alignment: .leading, spacing: 2) {
              if !account.name.isEmpty { Text(account.name).font(.headline) }
              Text(account.email).font(.subheadline).foregroundStyle(Theme.mutedForeground)
            }
          } else {
            row("Sign In to a Church", icon: "person.crop.circle.badge.plus") { then { model.requestSwitch(.signIn) } }
          }
        } header: { ListHeader(title: "Account") }
        .themedRow()
        Section {
          library("On This Device", icon: "iphone", open: model.showingDevice, note: nil) { then { model.requestSwitch(.device) } }
          ForEach(shown) { church in
            let open = !model.showingDevice && church.id == model.activeChurch?.id
            let note = model.offline && !model.churchesWithSaved.contains(church.id) ? "Nothing saved" : nil
            library(church.name, icon: "building.2", open: open, note: note) {
              RecentChurches.used(church.id)
              then { model.requestSwitch(.church(church)) }
            }
          }
          if model.churches.count >= Self.longList {
            NavigationLink { ChurchPickerView(inSheet: true) } label: { Label("All Churches", systemImage: "list.bullet") }
          }
        } header: { ListHeader(title: "Library") }
        .themedRow()
        Section {
          NavigationLink { StorageView() } label: { Label("Storage", systemImage: "internaldrive") }
          Picker(selection: Binding(get: { theme.mode }, set: { theme.choose($0) })) {
            ForEach(ThemeMode.allCases) { Text($0.label).tag($0) }
          } label: {
            Label("Appearance", systemImage: "circle.lefthalf.filled")
          }
          .pickerStyle(.menu)
          .tint(Theme.highlight)
        } header: { ListHeader(title: "Settings") }
        .themedRow()
        if model.isSignedIn {
          Section {
            Button(role: .destructive) { then { model.confirmingSignOut = true } } label: {
              Label("Sign Out", systemImage: "rectangle.portrait.and.arrow.right")
            }
            .foregroundStyle(Theme.destructive)
          }
          .themedRow()
        }
      }
      .sheetGroupedList()
      .navigationTitle("Account")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
    }
    .presentationDetents([.medium, .large])
    .presentationBackground { SheetBackground() }
    // an open sheet keeps the scheme it was shown with: the Appearance chosen here applies to it at once, as to the app behind it
    .preferredColorScheme(theme.colorScheme)
  }
  /// Closes the sheet, then runs `action` once it has gone (a question it asks then shows).
  private func then(_ action: @escaping () -> Void) {
    dismiss()
    Task { @MainActor in
      try? await Task.sleep(for: .milliseconds(350))
      action()
    }
  }
  private func row(_ title: String, icon: String, action: @escaping () -> Void) -> some View {
    Button(action: action) { Label(title, systemImage: icon).foregroundStyle(Theme.foreground) }
  }
  private func library(_ title: String, icon: String, open: Bool, note: String?, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      HStack {
        Label {
          VStack(alignment: .leading, spacing: 0) {
            Text(title).foregroundStyle(Theme.foreground)
            if let note { Text(note).font(.footnote).foregroundStyle(Theme.mutedForeground) }
          }
        } icon: {
          Image(systemName: icon)
        }
        Spacer()
        if open { Image(systemName: "checkmark").foregroundStyle(Theme.highlight).accessibilityLabel("Open") }
      }
    }
    .accessibilityAddTraits(open ? .isSelected : [])
  }
}
/// The churches this person opened last, newest first (kept on this device, for the short menu).
enum RecentChurches {
  private static let key = "library.recentChurches"
  static var ids: [String] { UserDefaults.standard.stringArray(forKey: key) ?? [] }
  static func used(_ id: String) {
    UserDefaults.standard.set(Array(([id] + ids.filter { $0 != id }).prefix(10)), forKey: key)
  }
  static func forget() { UserDefaults.standard.removeObject(forKey: key) }
}
