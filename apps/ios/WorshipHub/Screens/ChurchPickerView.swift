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
      ForEach(model.churches) { church in
        Button {
          Task {
            await model.choose(church)
            if model.problem == nil { dismiss() }
          }
        } label: {
          HStack {
            Text(church.name).foregroundStyle(Theme.foreground)
            Spacer()
            if church.id == model.activeChurch?.id { Image(systemName: "checkmark").foregroundStyle(Theme.highlight) }
          }
        }
        .themedRow()
      }
      if let problem = model.problem {
        Label(problem, systemImage: "exclamationmark.triangle").problemText().themedRow()
      }
    }
    .overlay {
      if model.churches.isEmpty {
        ContentUnavailableView("No Churches", systemImage: "building.2", description: Text("Ask a church admin to add you."))
      }
    }
    .appList()
    .navigationTitle("Churches")
    .toolbar {
      if inSheet {
        ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
      } else {
        ToolbarItem(placement: .cancellationAction) { Button("Sign Out") { Task { await model.signOut() } } }
      }
    }
  }
}
