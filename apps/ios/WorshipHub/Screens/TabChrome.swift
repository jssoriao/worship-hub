import SwiftUI
import WorshipHubKit
import WorshipHubTheme
/// The top of each tab, the same on Songs and Services: the open library's name (a church, or On This Device) as the large title,
/// and the account button on the right. The page's name is in the tab bar.
/// It owns what the account menu opens (Storage, the full church list).
struct TabChrome: ViewModifier {
  let title: String
  @State private var showingStorage = false
  /// the full church list ("All Churches…" in the menu, from 5 churches)
  @State private var choosingChurch = false
  @Environment(AppModel.self) private var model
  private var library: String {
    #if DEBUG
      // testing in the simulator: WORSHIPHUB_LIBRARY_NAME=<name> stands in for the church's name (a long one, for the layout)
      if let name = ProcessInfo.processInfo.environment["WORSHIPHUB_LIBRARY_NAME"] { return name }
    #endif
    return model.showingDevice ? "On This Device" : model.activeChurch?.name ?? title
  }
  func body(content: Content) -> some View {
    content
      .navigationTitle(library)
      .toolbar {
        ToolbarItem(placement: .topBarTrailing) { AccountMenu(showingStorage: $showingStorage, choosingChurch: $choosingChurch) }
      }
      // on the page, not in the toolbar button (a destination there may be ignored)
      .navigationDestination(isPresented: $showingStorage) { StorageView() }
      .sheet(isPresented: $choosingChurch) {
        NavigationStack { ChurchPickerView(inSheet: true) }.presentationBackground { SheetBackground() }
      }
      #if DEBUG
        // testing in the simulator: WORSHIPHUB_STORAGE=1 opens Storage (from the Songs tab)
        .task { if title == "Songs", ProcessInfo.processInfo.environment["WORSHIPHUB_STORAGE"] == "1" { showingStorage = true } }
      #endif
  }
}
/// The account button: libraries, Storage, Appearance, Sign Out.
struct AccountMenu: View {
  @Environment(AppModel.self) private var model
  @Environment(ThemeSetting.self) private var theme
  @Binding var showingStorage: Bool
  @Binding var choosingChurch: Bool
  var body: some View {
    Menu {
      if let account = model.account {
        Section(account.email) {}
        // the libraries: this device, then the person's churches (one at a time, never mixed)
        Section("Library") { LibraryMenuContent(choosingChurch: $choosingChurch) }
      } else {
        Button("Sign In to a Church", systemImage: "person.crop.circle.badge.plus") { model.requestSwitch(.signIn) }
      }
      Button("Storage", systemImage: "internaldrive") { showingStorage = true }
      Picker("Appearance", selection: Binding(get: { theme.mode }, set: { theme.choose($0) })) {
        ForEach(ThemeMode.allCases) { Text($0.label).tag($0) }
      }
      .pickerStyle(.menu)
      if model.isSignedIn {
        Button("Sign Out", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { model.confirmingSignOut = true }
      }
    } label: {
      Label("Libraries and Account", systemImage: "person.crop.circle")
    }
  }
}



