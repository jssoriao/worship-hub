import SwiftUI
import WorshipHubKit

@main
struct WorshipHubApp: App {
  @Environment(\.scenePhase) private var scenePhase
  @State private var model = AppModel(api: WorshipHub(baseURL: AppModel.apiURL, tokens: AppModel.tokens))

  var body: some Scene {
    WindowGroup {
      RootView()
        .environment(model)
        .task { await model.start() }
        .onChange(of: scenePhase) { _, now in
          if now == .active { Task { await model.refresh() } }
        }
    }
  }
}
