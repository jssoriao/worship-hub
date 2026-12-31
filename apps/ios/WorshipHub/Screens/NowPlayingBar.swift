import SwiftUI
import WorshipHubKit

/// The open song, docked at the bottom of every screen (above the tab bar): its name and play / pause. A tap opens the full
/// player.
struct NowPlayingBar: View {
  @Environment(AppModel.self) private var app
  @Environment(\.tabViewBottomAccessoryPlacement) private var placement

  private var player: PlayerModel { app.player }

  private var detail: String {
    switch player.phase {
    case .loading(let done, let total) where total > 0: "Downloading stems \(done) of \(total)"
    case .idle, .loading: "Opening…"
    case .failed(let message): message.hasPrefix("This song isn't downloaded") ? "Not downloaded" : "Can't open the song"
    case .askingMobileData: "Download on mobile data?"
    case .ready: [player.keyLabel, player.tempoLabel].compactMap { $0 }.joined(separator: " · ")
    }
  }

  var body: some View {
    HStack(spacing: 12) {
      Button { app.showingPlayer = true } label: {
        VStack(alignment: .leading, spacing: 0) {
          Text(player.song?.title ?? "").font(.subheadline.weight(.semibold)).lineLimit(1)
          if placement != .inline { Text(detail).font(.caption).foregroundStyle(Theme.mutedForeground).lineLimit(1) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(.rect)
      }
      .buttonStyle(.plain)
      .accessibilityHint("Opens the player")
      if player.phase == .ready {
        if placement != .inline {
          Button { player.skip(-5) } label: { Image(systemName: "gobackward.5").frame(width: 36, height: 36) }
            .accessibilityLabel("Back 5 seconds")
        }
        Button { player.togglePlay() } label: {
          Image(systemName: player.isPlaying ? "pause.fill" : "play.fill").font(.title3).frame(width: 40, height: 40)
        }
        .accessibilityLabel(player.isPlaying ? "Pause" : "Play")
      } else if case .loading = player.phase {
        ProgressView().tint(Theme.highlight)
      }
    }
    .buttonStyle(.plain)
    .foregroundStyle(Theme.foreground)
    .padding(.horizontal, 16)
  }
}
