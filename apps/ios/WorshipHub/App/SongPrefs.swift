import UIKit
import WorshipHubKit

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

  /// Charts follow the song while it plays (on unless turned off): each section to the top of the screen, and the sung
  /// line when a section is taller than the screen.
  static var follow: Bool {
    get {
      // a choice from the build that had "by section" and "by word" counts as on
      if let mode = store.string(forKey: "chart.followMode") { return mode != "off" }
      return store.object(forKey: "chart.follow") as? Bool ?? true
    }
    set {
      store.removeObject(forKey: "chart.followMode")
      store.set(newValue, forKey: "chart.follow")
    }
  }

  /// Charts as pages to swipe (iPad unless changed) or one long scroll (iPhone unless changed).
  static var pages: Bool {
    get { store.object(forKey: "chart.pages") as? Bool ?? (UIDevice.current.userInterfaceIdiom == .pad) }
    set { store.set(newValue, forKey: "chart.pages") }
  }

  /// text size of charts, 1 = normal
  /// columns on a page: 0 = automatic (two on a wide screen, else one), or 1 to 4; kept on the device for every chart
  static var columns: Int {
    get { min(4, max(0, store.integer(forKey: "chart.columns"))) }
    set { store.set(min(4, max(0, newValue)), forKey: "chart.columns") }
  }
  static var scale: Double {
    get { store.object(forKey: "chart.scale") as? Double ?? 1 }
    set { store.set(newValue, forKey: "chart.scale") }
  }

  /// What a church's songs left here (sign-out). Songs of this device's library and the chart display settings stay.
  static func forgetChurchSongs() {
    for name in store.dictionaryRepresentation().keys where SongPrefsPolicy.isChurchKey(name) {
      store.removeObject(forKey: name)
    }
  }
  /// One song's key and tempo, gone (it was deleted).
  static func forget(_ songId: String) {
    store.removeObject(forKey: "key.\(songId)")
    store.removeObject(forKey: "tempo.\(songId)")
  }
}
