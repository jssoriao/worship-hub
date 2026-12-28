import SwiftUI
import WorshipHubAudio
import WorshipHubKit

/// The full player, over every screen: the open song's transport, and its stems or its chart, with key, tempo and click
/// within reach of the thumb. The docked bar (NowPlayingBar) opens it.
struct PlayerView: View {
  @Environment(AppModel.self) private var app
  @Environment(\.dismiss) private var dismiss
  #if DEBUG
    // testing in the simulator: WORSHIPHUB_PAGE=chart opens on the chart
    @State private var page = ProcessInfo.processInfo.environment["WORSHIPHUB_PAGE"] == "chart" ? Page.chart : Page.stems
  #else
    @State private var page = Page.stems
  #endif
  /// where the position slider is while a finger moves it: the song seeks once, when it is let go
  @State private var dragging: Double?
  @State private var note: String?

  private enum Page: String, CaseIterable { case stems = "Stems", chart = "Chart" }
  private var player: PlayerModel { app.player }

  var body: some View {
    NavigationStack {
      Group {
        if let song = player.song {
          switch player.phase {
          case .idle, .loading:
            loading
          case .askingMobileData(let bytes):
            ContentUnavailableView {
              Label("Download on Mobile Data?", systemImage: "antenna.radiowaves.left.and.right")
            } description: {
              if let bytes { Text("About \(bytes.sizeText)") }
            } actions: {
              VStack(spacing: 12) {
                Button("Download") { player.answerMobileData(true) }.buttonStyle(.borderedProminent)
                Button("Always Download") { player.answerMobileData(true, always: true) }
                Button("Not Now", role: .cancel) { player.answerMobileData(false) }
              }
            }
          case .failed(let message):
            ContentUnavailableView {
              Label("Can't Open the Song", systemImage: "exclamationmark.triangle")
            } description: {
              Text(message)
            } actions: {
              Button("Try Again") {
                player.close()
                player.open(song)
              }
            }
          case .ready:
            VStack(spacing: 0) {
              transport.padding(.horizontal).padding(.top, 8)
              Picker("View", selection: $page) {
                ForEach(Page.allCases, id: \.self) { Text($0.rawValue).tag($0) }
              }
              .pickerStyle(.segmented)
              .padding()
              switch page {
              case .stems:
                List {
                  ForEach(Array(player.stems.enumerated()), id: \.element.id) { i, stem in
                    StemControl(index: i, stem: stem)
                  }
                }
                .listStyle(.plain)
              case .chart:
                ChartView(song: song, showsKeyBar: false)
              }
            }
            .safeAreaInset(edge: .bottom) { settings }
          }
        }
      }
      .modifier(NoteOverlay(note: $note))
      .navigationTitle(player.song?.title ?? "")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .principal) {
          Text(player.song?.title ?? "").font(.headline).lineLimit(2).multilineTextAlignment(.center).minimumScaleFactor(0.8)
        }
        ToolbarItem(placement: .cancellationAction) {
          Button { dismiss() } label: { Label("Close", systemImage: "chevron.down") }
        }
        ToolbarItem(placement: .primaryAction) {
          Menu {
            Button("Back to the Original Key and Tempo", systemImage: "arrow.uturn.backward") { player.resetKeyAndTempo() }
            Button("Reset the Mix", systemImage: "slider.horizontal.3") { player.resetMix() }
            if let song = player.song { RefreshSongButton(song: song, note: $note) }
            Button("Close the Song", systemImage: "xmark", role: .destructive) {
              dismiss()
              player.dismiss()
            }
          } label: {
            Label("More", systemImage: "ellipsis")
          }
        }
      }
    }
  }

  private var loading: some View {
    VStack(spacing: 12) {
      if case .loading(let done, let total) = player.phase, total > 0 {
        ProgressView(value: Double(done), total: Double(total))
          .frame(maxWidth: 240)
        Text("Downloading stems \(done) of \(total)").font(.subheadline).foregroundStyle(.secondary)
      } else {
        ProgressView()
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
  }

  private var transport: some View {
    VStack(spacing: 12) {
      Slider(
        value: Binding(get: { dragging ?? player.position }, set: { dragging = $0 }),
        in: 0...max(player.duration, 1)
      ) { editing in
        if !editing, let to = dragging {
          player.seek(to: to)
          dragging = nil
        }
      }
      .accessibilityLabel("Position")
      HStack {
        Text(clock(dragging ?? player.position))
        Spacer()
        Text("-" + clock(max(0, player.duration - (dragging ?? player.position))))
      }
      .font(.caption.monospacedDigit())
      .foregroundStyle(.secondary)
      HStack(spacing: 32) {
        Button { player.skip(-5) } label: { Image(systemName: "gobackward.5") }
          .accessibilityLabel("Back 5 seconds")
        Button { player.togglePlay() } label: {
          Image(systemName: player.isPlaying ? "pause.circle.fill" : "play.circle.fill").font(.system(size: 56))
        }
        .accessibilityLabel(player.isPlaying ? "Pause" : "Play")
        Button { player.skip(5) } label: { Image(systemName: "goforward.5") }
          .accessibilityLabel("Forward 5 seconds")
      }
      .font(.title2)
      .buttonStyle(.plain)
      .frame(maxWidth: .infinity)
    }
    .padding(.vertical, 4)
  }

  /// key, tempo and click, within reach of the thumb
  private var settings: some View {
    HStack(spacing: 4) {
      StepControl(value: player.keyLabel ?? "Key \(player.key > 0 ? "+" : "")\(player.key)", name: "Key") {
        player.stepKey(-1)
      } up: {
        player.stepKey(1)
      }
      Spacer(minLength: 0)
      StepControl(value: player.tempoLabel, name: "Tempo") {
        player.stepTempo(-1)
      } up: {
        player.stepTempo(1)
      }
      Spacer(minLength: 0)
      Button { player.toggleClick() } label: {
        Image(systemName: player.clickOn ? "metronome.fill" : "metronome")
          .font(.title3)
          .frame(width: 44, height: 44)
      }
      .accessibilityLabel("Click")
      .accessibilityValue(player.clickOn ? "On" : "Off")
    }
    .padding(.horizontal, 8)
    .padding(.vertical, 6)
    .glassEffect(.regular, in: .capsule)
    .padding(.horizontal)
    .padding(.bottom, 8)
  }

  private func clock(_ seconds: Double) -> String {
    let s = Int(seconds.rounded(.down))
    return String(format: "%d:%02d", s / 60, s % 60)
  }
}

/// One stem: its name, mute and solo, and its volume. A part of a combined stem is set in under it.
private struct StemControl: View {
  @Environment(AppModel.self) private var app
  let index: Int
  let stem: SongStem

  private var player: PlayerModel { app.player }
  private var state: MixState { player.mix.indices.contains(index) ? player.mix[index] : MixState() }
  private var heard: Bool { player.gains.indices.contains(index) && player.gains[index] > 0 }
  private var waiting: Bool { player.loaded.indices.contains(index) && !player.loaded[index] }
  private var isPart: Bool { !stem.mix && !stem.group.isEmpty && player.stems.contains { $0.mix && $0.group == stem.group } }

  var body: some View {
    // one row per stem: name, volume, mute, solo
    HStack(spacing: 8) {
      HStack(spacing: 4) {
        Text(stem.name)
          .lineLimit(1)
          .foregroundStyle(heard ? .primary : .secondary)
        if waiting { ProgressView().controlSize(.mini) }
      }
      .frame(width: isPart ? 96 : 112, alignment: .leading)
      Slider(value: Binding(get: { Double(state.volume) }, set: { player.setVolume(index, Float($0)) }), in: 0...1)
        .accessibilityLabel("\(stem.name) volume")
      toggle("M", on: state.muted, tint: .orange, label: "Mute \(stem.name)") { player.toggleMute(index) }
      toggle("S", on: state.solo, tint: .yellow, label: "Solo \(stem.name)") { player.toggleSolo(index) }
    }
    .padding(.leading, isPart ? 16 : 0)
  }

  private func toggle(_ letter: String, on: Bool, tint: Color, label: String, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      Text(letter)
        .font(.subheadline.bold())
        .frame(width: 44, height: 44)
        .background(on ? tint : Color.secondary.opacity(0.15), in: .rect(cornerRadius: 8))
        .foregroundStyle(on ? .black : .primary)
    }
    .buttonStyle(.plain)
    .accessibilityLabel(label)
    .accessibilityAddTraits(on ? .isSelected : [])
  }
}

/// − value + : one step down or up. The value reads as one line, however long.
private struct StepControl: View {
  let value: String
  let name: String
  let down: () -> Void
  let up: () -> Void

  var body: some View {
    HStack(spacing: 0) {
      Button(action: down) { Image(systemName: "minus").frame(width: 40, height: 44) }
        .accessibilityLabel("\(name) down")
      Text(value)
        .font(.subheadline.monospacedDigit())
        .lineLimit(1)
        .fixedSize()
        .accessibilityLabel(name)
        .accessibilityValue(value)
      Button(action: up) { Image(systemName: "plus").frame(width: 40, height: 44) }
        .accessibilityLabel("\(name) up")
    }
    .buttonStyle(.plain)
  }
}
