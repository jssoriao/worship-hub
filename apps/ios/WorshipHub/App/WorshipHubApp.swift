import SwiftUI
import WorshipHubKit

@main
struct WorshipHubApp: App {
  @State private var model = AppModel(api: WorshipHub(baseURL: AppModel.apiURL, tokens: AppModel.tokens))

  var body: some Scene {
    WindowGroup {
      RootView()
        .environment(model)
        .task { await model.start() }
    }
  }
}
