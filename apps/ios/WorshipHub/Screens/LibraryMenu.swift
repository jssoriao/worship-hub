import SwiftUI
import WorshipHubKit
/// The libraries to choose from: this device, then each church (one at a time, never mixed). A check marks the open one.
struct LibraryMenuContent: View {
  @Environment(AppModel.self) private var model
  var body: some View {
    Button { model.requestSwitch(.device) } label: {
      if model.showingDevice { Label("On This Device", systemImage: "checkmark") } else { Text("On This Device") }
    }
    ForEach(model.churches) { church in
      Button { model.requestSwitch(.church(church)) } label: {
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
    if !model.isSignedIn {
      Button("Sign In to a Church…", systemImage: "person.crop.circle.badge.plus") { model.requestSwitch(.signIn) }
    }
  }
}
