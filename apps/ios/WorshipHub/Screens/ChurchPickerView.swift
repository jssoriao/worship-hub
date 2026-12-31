import SwiftUI
import WorshipHubKit

/// The churches the person is in; choosing one makes it the session's church.
struct ChurchPickerView: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  /// shown as a sheet from the library (a Done button), rather than as the first screen
  var inSheet = false

  var body: some View {
    List {
      BrandHeader(markSize: 64)
        .frame(maxWidth: .infinity)
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
      Button {
        model.requestSwitch(.device)
        if inSheet { dismiss() }
      } label: {
        HStack {
          Label("On This Device", systemImage: "iphone").foregroundStyle(Theme.foreground)
          Spacer()
          if model.showingDevice { Image(systemName: "checkmark").foregroundStyle(Theme.highlight) }
        }
      }
      .themedRow()
      ForEach(model.churches) { church in
        Button {
          // counted at the tap, so a quicker later tap always wins
          let claim = model.claimChoice()
          Task {
            await model.choose(church, claimed: claim)
            if model.problem == nil { dismiss() }
          }
        } label: {
          HStack {
            VStack(alignment: .leading, spacing: 0) {
              Text(church.name).foregroundStyle(Theme.foreground)
              if model.offline, !model.churchesWithSaved.contains(church.id) {
                Text("Nothing saved").font(.footnote).foregroundStyle(Theme.mutedForeground)
              }
            }
            Spacer()
            if model.switchingTo == church.name { ProgressView() }
            else if church.id == model.activeChurch?.id { Image(systemName: "checkmark").foregroundStyle(Theme.highlight) }
          }
        }
        .themedRow()
      }
      if let problem = model.problem {
        Label(problem, systemImage: "exclamationmark.triangle").problemText().themedRow()
      }
    }
    .overlay(alignment: .bottom) {
      if model.churches.isEmpty {
        Text("No churches yet. Ask a church admin to add you.").font(.footnote).foregroundStyle(Theme.mutedForeground).padding()
      }
    }
    .appList()
    .navigationTitle("Churches")
    .toolbar {
      if inSheet {
        ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
      } else {
        ToolbarItem(placement: .cancellationAction) { Button("Sign Out") { model.confirmingSignOut = true } }
      }
    }
  }
}
