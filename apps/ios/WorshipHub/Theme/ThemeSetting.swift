import Observation
import SwiftUI
import WorshipHubTheme

/// Appearance: Dark (default), Light or System, kept on the device (not cleared at sign-out, like the web's).
@MainActor @Observable
final class ThemeSetting {
  private(set) var mode: ThemeMode
  private let defaults: UserDefaults

  init(defaults: UserDefaults = .standard) {
    self.defaults = defaults
    var stored = defaults.string(forKey: ThemeMode.storageKey)
    #if DEBUG
      // testing in the simulator: WORSHIPHUB_THEME=dark|light|system (does not change what is stored)
      if let forced = ProcessInfo.processInfo.environment["WORSHIPHUB_THEME"] { stored = forced }
    #endif
    mode = ThemeMode.parse(stored)
  }

  func choose(_ new: ThemeMode) {
    mode = new
    defaults.set(new.rawValue, forKey: ThemeMode.storageKey)
  }

  /// nil follows the system.
  var colorScheme: ColorScheme? {
    switch mode {
    case .dark: .dark
    case .light: .light
    case .system: nil
    }
  }
}
