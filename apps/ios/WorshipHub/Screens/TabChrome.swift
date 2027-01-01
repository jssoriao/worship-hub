import SwiftUI
import WorshipHubKit
import WorshipHubTheme
/// The top of each tab, the same on Songs and Services: the library's name on the left of the bar and the account button on the right;
/// the page's name (and the search field) is drawn under them by `TabHeader`, the first row of the page's list. It owns what the
/// account menu opens (Storage, the full church list).
struct TabChrome: ViewModifier {
  let title: String
  @State private var showingStorage = false
  /// the full church list ("All Churches…" in the menu, from 5 churches)
  @State private var choosingChurch = false
  func body(content: Content) -> some View {
    content
      // the title is the back button's label on pages opened from here; the page draws its own big title
      .navigationTitle(title)
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .principal) { Color.clear.frame(width: 1, height: 1).accessibilityHidden(true) }
        ToolbarItem(placement: .topBarLeading) { LibraryName() }
          .sharedBackgroundVisibility(.hidden)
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
/// The open library: a church's name, or On This Device.
private struct LibraryName: View {
  @Environment(AppModel.self) private var model
  var body: some View {
    Text(model.showingDevice ? "On This Device" : model.activeChurch?.name ?? "")
      .font(.subheadline.weight(.semibold))
      .foregroundStyle(Theme.mutedForeground)
      .lineLimit(2)
      .multilineTextAlignment(.leading)
      .fixedSize(horizontal: false, vertical: true)
      .frame(minWidth: 180, maxWidth: 260, alignment: .leading)
      .accessibilityAddTraits(.isHeader)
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

/// The first row of a tab's list: the page's name in large type, and for Songs the search field under it (always there when the tab
/// opens; it scrolls with the list, and a tap on the status bar brings the top back).
struct TabHeader: View {
  let title: String
  var search: Binding<String>? = nil
  var prompt = "Search"
  var body: some View {
    VStack(alignment: .leading, spacing: 12) {
      Text(title).font(.largeTitle.weight(.bold)).foregroundStyle(Theme.foreground).accessibilityAddTraits(.isHeader)
      if let search { SearchField(text: search, prompt: prompt) }
    }
    .padding(.top, -8)
    .listRowBackground(Color.clear)
    .listRowSeparator(.hidden)
    .listRowInsets(EdgeInsets(top: 0, leading: 4, bottom: 8, trailing: 4))
  }
}
/// A search field drawn as iOS draws one, on the app's colours.
private struct SearchField: View {
  @Binding var text: String
  let prompt: String
  @FocusState private var focused: Bool
  var body: some View {
    HStack(spacing: 8) {
      Image(systemName: "magnifyingglass").foregroundStyle(Theme.mutedForeground)
      TextField(prompt, text: $text)
        .focused($focused)
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .submitLabel(.search)
        .font(.body)
      if !text.isEmpty {
        Button { text = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(Theme.mutedForeground) }
          .buttonStyle(.plain)
          .accessibilityLabel("Clear Search")
      }
    }
    .padding(.horizontal, 12)
    .frame(minHeight: 44)
    .background(Theme.card, in: .capsule)
    .overlay(Capsule().stroke(Theme.border))
    .contentShape(.capsule)
    .onTapGesture { focused = true }
  }
}
