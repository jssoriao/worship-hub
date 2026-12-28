import SwiftUI
import WorshipHubAudio
import WorshipHubKit

/// Practice: the song's stems, the transport, key, tempo and click.
struct PlayerView: View {
  @Environment(AppModel.self) private var app
  let song: Song
  /// semitones a service plays it from the recording
  var serviceShift: Int?

  private var player: PlayerModel { app.player }

  var body: some View {
    Group {
      switch player.phase {
      case .idle, .loading:
        loading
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
        List {
          Section { transport }
          Section("Stems") {
            ForEach(Array(player.stems.enumerated()), id: \.element.id) { i, stem in
              StemControl(index: i, stem: stem)
            }
          }
        }
        .safeAreaInset(edge: .bottom) { settings }
      }
    }
    .navigationTitle(song.title)
    .navigationBarTitleDisplayMode(.inline)
    .task(id: song.id) { player.open(song, key: SongPrefs.key(song.id) != 0 ? nil : serviceShift) }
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
        value: Binding(get: { player.position }, set: { player.seek(to: $0) }),
        in: 0...max(player.duration, 1)
      )
      .accessibilityLabel("Position")
      HStack {
        Text(clock(player.position))
        Spacer()
        Text("-" + clock(max(0, player.duration - player.position)))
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
    VStack(alignment: .leading, spacing: 6) {
      HStack {
        Text(stem.name)
          .foregroundStyle(heard ? .primary : .secondary)
        if waiting { ProgressView().controlSize(.mini) }
        Spacer()
        toggle("M", on: state.muted, tint: .orange, label: "Mute \(stem.name)") { player.toggleMute(index) }
        toggle("S", on: state.solo, tint: .yellow, label: "Solo \(stem.name)") { player.toggleSolo(index) }
      }
      Slider(value: Binding(get: { Double(state.volume) }, set: { player.setVolume(index, Float($0)) }), in: 0...1)
        .accessibilityLabel("\(stem.name) volume")
    }
    .padding(.leading, isPart ? 16 : 0)
  }

  private func toggle(_ letter: String, on: Bool, tint: Color, label: String, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      Text(letter)
        .font(.subheadline.bold())
        .frame(width: 44, height: 36)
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
