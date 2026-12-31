import AVFoundation
import SwiftUI
import WorshipHubKit
/// A touch pad that reads the time of the touch itself (the event's timestamp), not the time the app got round to it.
struct TapPad: UIViewRepresentable {
  var onTap: (TimeInterval) -> Void
  func makeUIView(context: Context) -> PadView {
    let view = PadView()
    view.onTap = onTap
    view.isAccessibilityElement = true
    view.accessibilityLabel = "Tap"
    view.accessibilityTraits = .button
    return view
  }
  func updateUIView(_ view: PadView, context: Context) { view.onTap = onTap }
  final class PadView: UIView {
    var onTap: ((TimeInterval) -> Void)?
    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
      onTap?(event?.timestamp ?? ProcessInfo.processInfo.systemUptime)
    }
  }
}
/// Where the beat is set for a song of this device: typed BPM and time signature, tap tempo, or tapping along through the song.
struct BeatsSheet: View {
  @Environment(AppModel.self) private var model
  @Environment(\.dismiss) private var dismiss
  let song: Song
  @State private var bpm = ""
  @State private var meter = 4
  @State private var first = "0"
  @State private var nudge = 0
  @State private var tempo = TapTempo()
  @State private var duration: Double?
  @State private var hasBeats = false
  @State private var draft = BeatDraft()
  @State private var message: String?
  /// this sheet started the playback now running (a preview or a tap along): only that is stopped when the sheet ends
  @State private var playback = SheetPlayback()
  @State private var previewing = false
  private var player: PlayerModel { model.player }
  private var normal: Bool { abs(player.tempo - 1) < 1e-6 && player.key == 0 }
  private var ready: Bool { player.song?.id == song.id && player.phase == .ready }
  /// the beats Save would keep
  private var result: BeatSet? {
    if let set = draft.tapped { return set.shifted(by: nudge) }
    guard let duration, let value = Double(bpm.replacingOccurrences(of: ",", with: ".")), let start = Double(first.replacingOccurrences(of: ",", with: ".")) else { return nil }
    return BeatGrid.make(bpm: value, meter: meter, first: max(0, start), duration: duration)?.shifted(by: nudge)
  }
  var body: some View {
    NavigationStack {
      Form {
        if !normal && ready { resetGate }
        if draft.along == nil { settings } else { tapAlong }
        if let message { Section { Text(message).foregroundStyle(Theme.warning) }.themedRow() }
      }
      .sheetForm()
      .navigationTitle("Beat")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { endSession(); dismiss() } }
        ToolbarItem(placement: .confirmationAction) {
          Button("Save") { save(result) }.disabled(result == nil || draft.along != nil)
        }
      }
      .onChange(of: result) { _, set in if previewing, let set { player.previewBeats(set) } }
      .onDisappear { endSession() }
      .task {
        if let entry = await model.deviceEntry(song), let music = entry.music {
          bpm = music.bpm.formatted(.number.precision(.fractionLength(0...2)))
          meter = music.meter
          first = (Double(music.beats.first ?? 0) / 1000).formatted(.number.precision(.fractionLength(0...3)))
          hasBeats = true
          // the saved beats are the draft until the person types a new BPM or time signature
          draft = BeatDraft(saved: music)
        }
        duration = await model.deviceDuration(song)
        if player.song?.id != song.id { player.open(song) }
      }
    }
  }
  private var settings: some View {
    Group {
      Section {
        TextField("BPM", text: Binding(get: { bpm }, set: { bpm = $0; draft.clearTapped() })).keyboardType(.decimalPad).font(.body)
        Picker("Time Signature", selection: Binding(get: { meter }, set: { meter = $0; draft.clearTapped() })) {
          ForEach(Beats.meters, id: \.self) { Text("\($0) (\(Beats.meterLabel($0)))").tag($0) }
        }
      }.themedRow()
      Section("First Beat") {
        HStack {
          TextField("Seconds", text: Binding(get: { first }, set: { first = $0; draft.clearTapped() })).keyboardType(.decimalPad).font(.body)
          Button("Set to Playhead") { first = heard().formatted(.number.precision(.fractionLength(0...3))); draft.clearTapped() }
            .disabled(!ready)
        }
        Stepper("Nudge \(nudge) ms", value: $nudge, in: -500...500, step: 10)
      }.themedRow()
      Section {
        Button(previewing ? "Stop Preview" : "Preview with Click", systemImage: previewing ? "stop.fill" : "play.fill") { togglePreview() }
          .disabled(!ready || result == nil || !normal)
      } footer: {
        Text("Plays the song with this beat as a click.")
      }.themedRow()
      Section("Tap Tempo") {
        ZStack {
          RoundedRectangle(cornerRadius: 12).fill(Theme.highlight.opacity(0.15))
          Text(tempo.bpm.map { "\(Int($0.rounded())) bpm" } ?? (tempo.taps.isEmpty ? "Tap" : "\(tempo.taps.count) taps")).font(.title3.monospacedDigit())
          TapPad { tapTempo($0) }
        }
        .frame(height: 88)
        .accessibilityLabel("Tap the beat")
      }.themedRow()
      Section {
        Button("Tap Along…", systemImage: "hand.tap") { startAlong() }.disabled(!ready || duration == nil)
      } footer: {
        Text("Tap every beat while the song plays from the start.")
      }.themedRow()
      if hasBeats {
        Section { Button("Clear Beats", role: .destructive) { save(nil) }.foregroundStyle(Theme.destructive) }.themedRow()
      }
    }
  }
  /// Tap tempo, tap along and the preview need the song as recorded.
  private var resetGate: some View {
    Section {
      Text("Key or tempo isn't as recorded.")
      Button("Reset Key and Tempo", systemImage: "arrow.uturn.backward") { player.resetKeyAndTempo() }
    }.themedRow()
  }
  private var tapAlong: some View {
    let taps = draft.along ?? []
    return Group {
      Section {
        HStack(spacing: 14) {
          ForEach(1...meter, id: \.self) { n in
            Text("\(n)").font(.title2.monospacedDigit().weight(.semibold))
              .frame(width: 36, height: 36)
              .background((!taps.isEmpty && (taps.count - 1 + draft.downbeatShift) % meter + 1 == n) ? Theme.highlight : Theme.mutedForeground.opacity(0.2), in: .circle)
          }
        }
        .frame(maxWidth: .infinity)
        ZStack {
          RoundedRectangle(cornerRadius: 12).fill(Theme.highlight.opacity(0.15))
          Text("\(taps.count) taps").font(.title3.monospacedDigit())
          TapPad { tapAlongBeat($0) }
        }
        .frame(height: 140)
      }.themedRow()
      Section {
        Button("Undo Last Tap", systemImage: "arrow.uturn.backward") { draft.along?.removeLast() }.disabled(taps.isEmpty)
        Stepper("Shift Downbeat \(draft.downbeatShift)", value: $draft.downbeatShift, in: -(meter - 1)...(meter - 1))
        Button("Done", systemImage: "checkmark") { finishAlong() }.disabled(taps.count < TapAlong.minTaps)
        Button("Cancel Tap Along", role: .cancel) { stopAlong(); draft.cancelAlong() }
      }.themedRow()
    }
  }
  // MARK: Time
  private func heard(at timestamp: TimeInterval? = nil) -> Double {
    let session = AVAudioSession.sharedInstance()
    let now = ProcessInfo.processInfo.systemUptime
    return max(0, Beats.heardPosition(position: player.livePosition, eventTimestamp: timestamp ?? now, now: now, outputLatency: session.outputLatency, ioBuffer: session.ioBufferDuration))
  }
  private func tapTempo(_ timestamp: TimeInterval) {
    if player.isPlaying, !normal {
      message = "Set tempo and key to normal first."
      return
    }
    message = nil
    tempo.tap(at: timestamp)
    if let value = tempo.bpm {
      bpm = value.formatted(.number.precision(.fractionLength(0...1)))
      draft.clearTapped()
    }
  }
  private func startAlong() {
    guard normal else {
      message = "Set tempo and key to normal first."
      return
    }
    message = nil
    draft.startAlong()
    endPreview()
    playback.begin(wasPlaying: player.isPlaying)
    player.playFromStart()
  }
  private func tapAlongBeat(_ timestamp: TimeInterval) {
    guard player.isPlaying else { return }
    draft.along?.append(heard(at: timestamp))
  }
  private func finishAlong() {
    stopAlong()
    guard let duration, draft.finishAlong(meter: meter, duration: duration), let set = draft.tapped else {
      message = "Tap at least \(TapAlong.minTaps) beats."
      return
    }
    bpm = set.bpm.formatted(.number.precision(.fractionLength(0...1)))
    first = (Double(set.beats.first ?? 0) / 1000).formatted(.number.precision(.fractionLength(0...3)))
  }
  /// Stops playback only if this sheet started it.
  private func stopAlong() {
    if playback.shouldStop(isPlaying: player.isPlaying) { player.togglePlay() }
  }
  private func togglePreview() {
    if previewing {
      endPreview()
      if playback.shouldStop(isPlaying: player.isPlaying) { player.togglePlay() }
    } else if let set = result {
      previewing = true
      player.previewBeats(set)
      if !player.isPlaying {
        // from just before the first beat
        player.seekTo(max(0, Double(set.beats.first ?? 0) / 1000 - 1))
        playback.begin(wasPlaying: false)
        player.togglePlay()
      }
    }
  }
  private func endPreview() {
    previewing = false
    player.endPreview()
  }
  /// The sheet ends: the click and the saved beats are back, and playback it started stops.
  private func endSession() {
    endPreview()
    stopAlong()
  }
  private func save(_ set: BeatSet?) {
    endSession()
    Task {
      if let error = await model.saveBeats(song, set) { message = error } else { dismiss() }
    }
  }
}
