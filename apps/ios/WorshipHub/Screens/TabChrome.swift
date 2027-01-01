import SwiftUI
import WorshipHubKit
import WorshipHubTheme
/// The top of each tab, the same on Songs and Services: the open library's name (a church, or On This Device) as the large title,
/// and the account button on the right. The page's name is in the tab bar.
/// It owns what the account menu opens (Storage, the full church list).
struct TabChrome: ViewModifier {
  let title: String
  @State private var showingAccount = false
  #if DEBUG
    @State private var showingStorage = false
  #endif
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
        ToolbarItem(placement: .topBarTrailing) { AccountButton(showing: $showingAccount) }
      }
      .sheet(isPresented: $showingAccount) { AccountSheet() }
      #if DEBUG
        // testing in the simulator: WORSHIPHUB_STORAGE=1 opens Storage, WORSHIPHUB_ACCOUNT=1 the Account sheet (from the Songs tab)
        .navigationDestination(isPresented: $showingStorage) { StorageView() }
        .task {
          guard title == "Songs" else { return }
          let env = ProcessInfo.processInfo.environment
          if env["WORSHIPHUB_STORAGE"] == "1" { showingStorage = true }
          if env["WORSHIPHUB_ACCOUNT"] == "1" { showingAccount = true }
        }
      #endif
  }
}
/// The account button: opens the Account sheet (libraries, Storage, Appearance, Sign Out).
struct AccountButton: View {
  @Binding var showing: Bool
  var body: some View {
    Button { showing = true } label: { Label("Account and Libraries", systemImage: "person.crop.circle") }
  }
}



