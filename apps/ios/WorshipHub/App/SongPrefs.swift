import UIKit

/// What this device remembers per song, so the chart and Practice agree: the key it is played in (semitones from the
/// recording) and the tempo. And for every chart: Numbers or Letters, and the text size.
enum SongPrefs {
  private static var store: UserDefaults { .standard }

  static func key(_ songId: String) -> Int { store.integer(forKey: "key.\(songId)") }

  static func setKey(_ semitones: Int, for songId: String) {
    semitones == 0 ? store.removeObject(forKey: "key.\(songId)") : store.set(semitones, forKey: "key.\(songId)")
  }

  static func tempo(_ songId: String) -> Double {
    let rate = store.double(forKey: "tempo.\(songId)")
    return rate > 0 ? rate : 1
  }

  static func setTempo(_ rate: Double, for songId: String) {
    abs(rate - 1) < 1e-6 ? store.removeObject(forKey: "tempo.\(songId)") : store.set(rate, forKey: "tempo.\(songId)")
  }

  static var numbers: Bool {
    get { store.bool(forKey: "chart.numbers") }
    set { store.set(newValue, forKey: "chart.numbers") }
  }

  /// How a chart follows the song while it plays: not at all, by section, or by the line and word being sung.
  enum Follow: String, CaseIterable {
    case off, sections, words
  }

  /// by section unless changed (the old on/off switch is read once)
  static var follow: Follow {
    get {
      if let mode = store.string(forKey: "chart.followMode").flatMap(Follow.init) { return mode }
      return (store.object(forKey: "chart.follow") as? Bool ?? true) ? .sections : .off
    }
    set { store.set(newValue.rawValue, forKey: "chart.followMode") }
  }

  /// Charts as pages to swipe (iPad unless changed) or one long scroll (iPhone unless changed).
  static var pages: Bool {
    get { store.object(forKey: "chart.pages") as? Bool ?? (UIDevice.current.userInterfaceIdiom == .pad) }
    set { store.set(newValue, forKey: "chart.pages") }
  }

  /// text size of charts, 1 = normal
  static var scale: Double {
    get { store.object(forKey: "chart.scale") as? Double ?? 1 }
    set { store.set(newValue, forKey: "chart.scale") }
  }

  /// Everything, gone (sign-out).
  static func forget() {
    for name in store.dictionaryRepresentation().keys where name.hasPrefix("key.") || name.hasPrefix("tempo.") || name.hasPrefix("chart.") {
      store.removeObject(forKey: name)
    }
  }
}
