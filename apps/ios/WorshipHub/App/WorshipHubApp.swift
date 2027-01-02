import SwiftUI
import WorshipHubKit
@main
struct WorshipHubApp: App {
  @Environment(\.scenePhase) private var scenePhase
  @State private var model = AppModel(api: WorshipHub(baseURL: AppModel.apiURL, tokens: AppModel.tokens))
  @State private var theme = ThemeSetting()
  init() { Theme.styleBars() }
  var body: some Scene {
    WindowGroup {
      RootView()
        .environment(model)
        .environment(theme)
        .background { AppBackground() }
        .foregroundStyle(Theme.foreground)
        .tint(Theme.highlight)
        .preferredColorScheme(theme.colorScheme)
        // also on the windows themselves (set once at launch, then on each choice), which reaches open sheets and covers
        .onAppear { theme.applyToWindows() }
        .task { await model.start() }
        // a zip shared to the app always goes to the device library
        .onOpenURL { model.openIn($0) }
        #if DEBUG
          // testing in the simulator: WORSHIPHUB_IMPORT=<zip or folder> (and WORSHIPHUB_IMPORT_TITLE) imports it into the device library
          .task {
            guard let path = ProcessInfo.processInfo.environment["WORSHIPHUB_IMPORT"] else { return }
            await model.debugImport(URL(fileURLWithPath: path), title: ProcessInfo.processInfo.environment["WORSHIPHUB_IMPORT_TITLE"] ?? "Test Song")
          }
          // WORSHIPHUB_SWITCH=<steps>: library switches as taps would make them (AppModel.debugSwitches)
          .task {
            guard let steps = ProcessInfo.processInfo.environment["WORSHIPHUB_SWITCH"] else { return }
            await model.debugSwitches(steps)
          }
          // WORSHIPHUB_SELFCHECK=<folder>: the device library's flows on real files (SelfCheck.swift)
          .task {
            guard let path = ProcessInfo.processInfo.environment["WORSHIPHUB_SELFCHECK"] else { return }
            await model.selfCheck(URL(fileURLWithPath: path, isDirectory: true))
          }
        #endif
        .onChange(of: scenePhase) { _, now in
          if now == .active { Task { await model.refresh() } }
        }
    }
  }
}
