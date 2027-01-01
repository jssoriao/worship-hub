import SwiftUI
import WorshipHubKit
/// The libraries to choose from: this device, then each church (one at a time, never mixed). A check marks the open one.
struct LibraryMenuContent: View {
  @Environment(AppModel.self) private var model
  /// opens the full, searchable church list (from 5 churches the menu shows only some)
  @Binding var choosingChurch: Bool
  /// from this many churches the menu shortens to the open one, the 2 used last and "All Churches…"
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
    Button { model.requestSwitch(.device) } label: {
      if model.showingDevice { Label("On This Device", systemImage: "checkmark") } else { Text("On This Device") }
    }
    ForEach(shown) { church in
      Button {
        RecentChurches.used(church.id)
        model.requestSwitch(.church(church))
      } label: {
        if !model.showingDevice, church.id == model.activeChurch?.id {
          Label(church.name, systemImage: "checkmark")
        } else if model.offline, !model.churchesWithSaved.contains(church.id) {
          // offline, a church with nothing saved can't open: said here, before the tap
          Text(church.name)
          Text("Nothing saved")
        } else {
          Text(church.name)
        }
      }
    }
    if model.churches.count >= Self.longList {
      Button("All Churches…", systemImage: "list.bullet") { choosingChurch = true }
    }
    if !model.isSignedIn {
      Button("Sign In to a Church…", systemImage: "person.crop.circle.badge.plus") { model.requestSwitch(.signIn) }
    }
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
