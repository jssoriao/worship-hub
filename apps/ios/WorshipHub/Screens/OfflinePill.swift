import SwiftUI
import WorshipHubKit
/// A calm note under the title while the server can't be reached: what is on screen is the saved copy. Not a button, not an error.
struct OfflinePill: View {
  @Environment(AppModel.self) private var model
  /// the saved copy is shown as is; its age is said once it is over a day old
  private var line: String {
    if model.showingDevice { return "Offline" }
    if let at = model.offlineSavedAt, Date().timeIntervalSince(at) > 86_400 {
      return "Offline · showing saved copy from \(at.formatted(.dateTime.month(.abbreviated).day().hour().minute()))"
    }
    return "Offline · showing saved copy"
  }
  var body: some View {
    if model.offline || model.pendingChurch != nil {
      VStack(spacing: 2) {
        Label(line, systemImage: "wifi.slash")
          .font(.footnote.weight(.medium))
          .foregroundStyle(Theme.foreground)
        if let pending = model.pendingChurch, !model.showingDevice {
          Text("\(pending.name) opened offline. The server is told when you're back online.")
            .font(.caption)
            .foregroundStyle(Theme.mutedForeground)
        }
      }
      .multilineTextAlignment(.center)
      .padding(.horizontal, 14)
      .padding(.vertical, 6)
      .glassEffect(.regular, in: .capsule)
      .padding(.vertical, 4)
      .accessibilityElement(children: .combine)
      .accessibilityAddTraits(.isStaticText)
    }
  }
}
