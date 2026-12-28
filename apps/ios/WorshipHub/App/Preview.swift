import WorshipHubKit

extension AppModel {
  /// For SwiftUI previews: no network, no stored session.
  static var preview: AppModel { AppModel(api: WorshipHub(tokens: MemoryTokenStore())) }
}
