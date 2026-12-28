import Foundation
import Network
import Observation

/// The connection: none, Wi-Fi, or mobile data (or another paid one, such as a phone's hotspot).
@MainActor @Observable
final class Connection {
  static let shared = Connection()

  private(set) var online = true
  /// mobile data, a hotspot or Low Data Mode: stems wait for a yes, and come in the smaller quality
  private(set) var metered = false

  private let monitor = NWPathMonitor()

  private init() {
    monitor.pathUpdateHandler = { path in
      let online = path.status == .satisfied
      let metered = path.isExpensive || path.isConstrained
      Task { @MainActor in
        Connection.shared.online = online
        Connection.shared.metered = metered
      }
    }
    monitor.start(queue: DispatchQueue(label: "connection"))
  }
}

/// The download choices, kept on the device.
enum OfflinePrefs {
  enum Quality: String, CaseIterable, Identifiable {
    case auto, standard, saver, original
    var id: String { rawValue }
    var label: String {
      switch self {
      case .auto: "Auto"
      case .standard: "Standard"
      case .saver: "Data Saver"
      case .original: "Original"
      }
    }
  }

  private static var store: UserDefaults { .standard }

  /// Auto: data saver on mobile data, standard on Wi-Fi.
  static var quality: Quality {
    get { store.string(forKey: "offline.quality").flatMap(Quality.init) ?? .auto }
    set { store.set(newValue.rawValue, forKey: "offline.quality") }
  }

  /// Stems download on mobile data without asking.
  static var stemsOnMobileData: Bool {
    get { store.bool(forKey: "offline.stemsOnMobileData") }
    set { store.set(newValue, forKey: "offline.stemsOnMobileData") }
  }

  /// The next service whose songs were offered on mobile data (asked once per service).
  static var askedForService: String? {
    get { store.string(forKey: "offline.askedForService") }
    set { store.set(newValue, forKey: "offline.askedForService") }
  }

  static func forget() {
    for key in ["offline.askedForService"] { store.removeObject(forKey: key) }
  }
}

extension Int64 {
  /// "36 MB"
  var sizeText: String { ByteCountFormatter.string(fromByteCount: self, countStyle: .file) }
}
