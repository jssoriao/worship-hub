/// The two looks.
public enum ThemeScheme: String, Sendable { case dark, light }

/// The setting a person chooses: same names and order as the web. Dark is the default.
public enum ThemeMode: String, CaseIterable, Identifiable, Sendable {
  case dark, light, system
  public var id: String { rawValue }
  public static let storageKey = "worship-hub.theme"
  public static let `default`: ThemeMode = .dark

  public var label: String {
    switch self {
    case .dark: "Dark"
    case .light: "Light"
    case .system: "System"
    }
  }

  /// Anything unknown (or nothing stored) is Dark.
  public static func parse(_ value: String?) -> ThemeMode { value.flatMap(ThemeMode.init(rawValue:)) ?? .default }

  /// The look this setting shows when the system is dark or light.
  public func resolve(systemIsDark: Bool) -> ThemeScheme {
    switch self {
    case .dark: .dark
    case .light: .light
    case .system: systemIsDark ? .dark : .light
    }
  }
}
