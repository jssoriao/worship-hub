import SwiftUI
import WorshipHubKit

/// "Refresh Song" for a menu: checks the song's chart and stems manifest with the server again. `note` gets what happened.
struct RefreshSongButton: View {
  @Environment(AppModel.self) private var app
  let song: Song
  @Binding var note: String?

  var body: some View {
    Button("Refresh Song", systemImage: "arrow.clockwise") {
      Task { note = await app.refreshSong(song) }
    }
    .disabled(app.refreshing.contains(song.id) || app.offline)
  }
}

/// A short note at the top ("Up to date", "Updated"), gone after a moment.
struct NoteOverlay: ViewModifier {
  @Binding var note: String?

  func body(content: Content) -> some View {
    content.overlay(alignment: .top) {
      if let note {
        Text(note)
          .font(.subheadline)
          .foregroundStyle(Theme.foreground)
          .padding(.horizontal, 16)
          .padding(.vertical, 10)
          .glassEffect(.regular, in: .capsule)
          .padding(.top, 8)
          .transition(.opacity)
          .accessibilityAddTraits(.isStaticText)
          .task(id: note) {
            try? await Task.sleep(for: .seconds(2))
            withAnimation { self.note = nil }
          }
      }
    }
    .animation(.default, value: note)
  }
}
