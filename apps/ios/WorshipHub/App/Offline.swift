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

  /// called when the path comes back (a hint to catch up: whether the server answers is decided by the request itself)
  var onReconnect: (@MainActor () -> Void)?

  private let monitor = NWPathMonitor()

  private init() {
    monitor.pathUpdateHandler = { path in
      let online = path.status == .satisfied
      let metered = path.isExpensive || path.isConstrained
      Task { @MainActor in
        let back = online && !Connection.shared.online
        Connection.shared.online = online
        Connection.shared.metered = metered
        if back { Connection.shared.onReconnect?() }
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

  /// The church opened offline that the server has not been told about (kept across launches, gone with the saved data).
  static var offlineChoice: String? {
    get { store.string(forKey: "offline.choice") }
    set { store.set(newValue, forKey: "offline.choice") }
  }
  /// The signed-in person last had This Device's songs open (the next launch opens them again).
  static var onDevice: Bool {
    get { store.bool(forKey: "library.onDevice") }
    set { store.set(newValue, forKey: "library.onDevice") }
  }
  static func forget() {
    store.removeObject(forKey: "offline.choice")
    store.removeObject(forKey: "library.onDevice")
  }
}

extension Int64 {
  /// "36 MB"
  var sizeText: String { ByteCountFormatter.string(fromByteCount: self, countStyle: .file) }
}
