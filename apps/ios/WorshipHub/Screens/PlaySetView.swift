import SwiftUI
import WorshipHubKit
import WorshipHubMusic
import WorshipHubTheme
/// A service's songs, one chart at a time, full screen, for playing live: no stems, so pages turn by hand (swipe or the page buttons);
/// past the last page is the next song. Each song in the key the service plays it in. The screen stays on while it is open.
struct PlaySetView: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  @Environment(\.horizontalSizeClass) private var width
  @Environment(ThemeSetting.self) private var theme
  /// only the chart on screen: no bars, no strip, no status bar (a tap on the chart, or the button, toggles it)
  @State private var full = false
  /// the chart's page on screen and its number of pages
  @State private var pageOf = (1, 1)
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
            ChartView(song: current.song, serviceShift: current.shift, showsKeyBar: false, playSet: PlaySetTurn { go(index + $0) }, bare: full, onPage: { pageOf = ($0, $1) })
              .id(current.id)
              .simultaneousGesture(TapGesture().onEnded { withAnimation(.easeInOut(duration: 0.2)) { full.toggle() } })
          } else {
            ContentUnavailableView("No Songs in This Service", systemImage: "music.note.list")
          }
        }
        if entries.count > 1 && !full { strip }
      }
      .background { AppBackground() }
      .safeAreaInset(edge: .top) { if !full { OfflinePill() } }
      // full screen: one slim line on top (the song, where it is in the set and on which page, its key) and a button to come back
      // (the tap on the chart does the same)
      .safeAreaInset(edge: .top, spacing: 0) {
        if full, let current {
          HStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 0) {
              Text(current.song.title).font(.subheadline.weight(.semibold)).lineLimit(1)
              Text(fullCaption).font(.caption).foregroundStyle(Theme.mutedForeground).lineLimit(1)
            }
            Spacer(minLength: 0)
            Button { withAnimation(.easeInOut(duration: 0.2)) { full = false } } label: {
              Image(systemName: "arrow.down.right.and.arrow.up.left").font(.footnote.weight(.semibold)).frame(width: 44, height: 44)
            }
            .buttonStyle(.plain)
            .glassEffect(.regular, in: .circle)
            .accessibilityLabel("Show Controls")
          }
          .padding(.leading, 16)
          .padding(.trailing, 8)
          .padding(.top, 4)
          .accessibilityElement(children: .contain)
        }
      }
      .toolbar(full ? .hidden : .visible, for: .navigationBar)
      .statusBarHidden(full)
      .persistentSystemOverlays(full ? .hidden : .automatic)
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
        ToolbarItem(placement: .topBarTrailing) {
          Button { withAnimation(.easeInOut(duration: 0.2)) { full = true } } label: {
            Label("Full Screen", systemImage: "arrow.up.left.and.arrow.down.right")
          }
        }
        ToolbarItem(placement: .principal) {
          VStack(spacing: 0) {
            Text(current?.song.title ?? title).font(.headline).lineLimit(1)
            Text(caption).font(.caption).foregroundStyle(Theme.mutedForeground).lineLimit(1)
          }
          .accessibilityElement(children: .combine)
        }
      }
    }
    // an open cover keeps the scheme it was shown with: the Appearance chosen in the Aa menu applies here at once
    .preferredColorScheme(theme.colorScheme)
    .onAppear {
      UIApplication.shared.isIdleTimerDisabled = true
      #if DEBUG
        // testing in the simulator: WORSHIPHUB_PLAYSET_FULL=1 starts in full screen
        if ProcessInfo.processInfo.environment["WORSHIPHUB_PLAYSET_FULL"] == "1" { full = true }
      #endif
    }
    .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
  }
  /// "Song 1 of 3 · Page 1 of 2 · Key F#"
  private var fullCaption: String {
    guard let current else { return "" }
    return ["Song \(index + 1) of \(entries.count)", "Page \(pageOf.0) of \(pageOf.1)", current.key.map { "Key \($0)" }]
      .compactMap { $0 }.joined(separator: " · ")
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
