import SwiftUI
import WorshipHubKit
import WorshipHubMusic
/// A service's songs, one chart at a time, full screen, for playing live: no stems, so pages turn by hand (swipe or the page buttons);
/// past the last page is the next song. Each song in the key the service plays it in. The screen stays on while it is open.
struct PlaySetView: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  @Environment(\.horizontalSizeClass) private var width
  struct Entry: Identifiable {
    let id: String
    let song: Song
    let shift: Int?
    let key: String?
  }
  let title: String
  let entries: [Entry]
  @State private var index: Int
  init(service: Service, songs: [Song], start: Int = 0) {
    title = ServiceText.name(title: service.title, date: service.date)
    entries = service.order.compactMap { item in
      guard item.kind == .song, !item.archived, let song = songs.first(where: { $0.id == item.songId }) else { return nil }
      return Entry(id: item.id, song: song, shift: Chords.serviceShift(songKey: item.songKey, serviceKey: item.key), key: item.key ?? item.songKey)
    }
    _index = State(initialValue: min(max(0, start), max(0, entries.count - 1)))
  }
  private var current: Entry? { entries.indices.contains(index) ? entries[index] : nil }
  var body: some View {
    NavigationStack {
      // the song strip is a row of its own under the chart, so a page ends above it
      VStack(spacing: 0) {
        Group {
          if let current {
            ChartView(song: current.song, serviceShift: current.shift, showsKeyBar: false, playSet: PlaySetTurn { go(index + $0) })
              .id(current.id)
          } else {
            ContentUnavailableView("No Songs in This Service", systemImage: "music.note.list")
          }
        }
        if entries.count > 1 { strip }
      }
      .background { AppBackground() }
      .safeAreaInset(edge: .top) { OfflinePill() }
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
        ToolbarItem(placement: .principal) {
          VStack(spacing: 0) {
            Text(current?.song.title ?? title).font(.headline).lineLimit(1)
            Text(caption).font(.caption).foregroundStyle(Theme.mutedForeground).lineLimit(1)
          }
          .accessibilityElement(children: .combine)
        }
      }
    }
    .onAppear { UIApplication.shared.isIdleTimerDisabled = true }
    .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
  }
  private var caption: String {
    guard let current else { return title }
    return ["Song \(index + 1) of \(entries.count)", current.key.map { "Key \($0)" }].compactMap { $0 }.joined(separator: " · ")
  }
  private func go(_ to: Int) {
    guard entries.indices.contains(to), to != index else { return }
    withAnimation(.easeInOut(duration: 0.2)) { index = to }
  }
  /// The set's songs: previous, numbered chips (with names on a wide screen), next.
  private var strip: some View {
    HStack(spacing: 4) {
      Button { go(index - 1) } label: { Image(systemName: "backward.end.fill").frame(width: 44, height: 44) }
        .disabled(index == 0)
        .accessibilityLabel("Previous Song")
      ScrollViewReader { reader in
        ScrollView(.horizontal) {
          HStack(spacing: 6) {
            ForEach(Array(entries.enumerated()), id: \.element.id) { n, entry in
              Button { go(n) } label: {
                Text(width == .regular ? "\(n + 1)  \(entry.song.title)" : "\(n + 1)")
                  .font(.subheadline.weight(n == index ? .semibold : .regular))
                  .lineLimit(1)
                  .frame(minWidth: 36, minHeight: 36)
                  .padding(.horizontal, width == .regular ? 10 : 4)
                  .foregroundStyle(n == index ? Theme.brandForeground : Theme.foreground)
                  .background(n == index ? AnyShapeStyle(Theme.brandGradient) : AnyShapeStyle(Theme.card), in: .capsule)
              }
              .buttonStyle(.plain)
              .id(n)
              .accessibilityLabel("Song \(n + 1), \(entry.song.title)")
              .accessibilityAddTraits(n == index ? .isSelected : [])
            }
          }
          .padding(.horizontal, 4)
        }
        .scrollIndicators(.hidden)
        .onChange(of: index, initial: true) { _, now in withAnimation { reader.scrollTo(now, anchor: .center) } }
      }
      Button { go(index + 1) } label: { Image(systemName: "forward.end.fill").frame(width: 44, height: 44) }
        .disabled(index >= entries.count - 1)
        .accessibilityLabel("Next Song")
    }
    .buttonStyle(.plain)
    .padding(.horizontal, 6)
    .padding(.vertical, 2)
    .glassEffect(.regular, in: .capsule)
    .padding(.horizontal, 12)
    .padding(.bottom, 4)
  }
}
