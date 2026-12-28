import Testing
@testable import WorshipHubAudio

/// drums (combined) with kick and snare, and a bass on its own
private let layout = [
  StemLayout(group: "drums", mix: true), StemLayout(group: "drums", mix: false), StemLayout(group: "drums", mix: false), StemLayout(group: "", mix: false),
]
private let all = [true, true, true, true]
private func gains(_ mix: [MixState], loaded: [Bool] = all) -> [Float] { Mix.compute(layout, mix, loaded: loaded).gains }
private let plain = [MixState(), MixState(), MixState(), MixState()]

@Suite struct MixRules {
  @Test func familiesAndLazyParts() {
    #expect(Mix.families(layout) == [Family(parent: 0, children: [1, 2])])
    #expect(Mix.lazyFlags(layout) == [false, true, true, false])
    // a combined stem with no parts is a single stem
    #expect(Mix.families([StemLayout(group: "keys", mix: true)]).isEmpty)
  }

  @Test func untouchedPartsLetTheCombinedStemPlayAlone() {
    #expect(gains(plain) == [1, 0, 0, 1])
  }

  @Test func touchingAPartPlaysThePartsInstead() {
    var mix = plain
    mix[2].muted = true
    #expect(gains(mix) == [0, 1, 0, 1])
    mix[2] = MixState(volume: 0.5)
    #expect(gains(mix) == [0, 1, 0.5, 1])
  }

  @Test func theCombinedStemKeepsPlayingUntilThePartsArrive() {
    var mix = plain
    mix[1].solo = true
    let result = Mix.compute(layout, mix, loaded: [true, false, false, true])
    #expect(result.gains == [1, 0, 0, 0])
    #expect(result.need == [1])
    let arrived = Mix.compute(layout, mix, loaded: [true, true, false, true])
    #expect(arrived.gains == [0, 1, 0, 0])
    #expect(arrived.warm == [2])
  }

  @Test func muteWinsAndSoloSilencesTheRest() {
    var mix = plain
    mix[3].solo = true
    #expect(gains(mix) == [0, 0, 0, 1])
    mix[3].muted = true
    #expect(gains(mix) == [0, 0, 0, 0])
    mix = plain
    mix[0].muted = true
    mix[1].solo = true
    #expect(gains(mix) == [0, 0, 0, 0])
  }

  @Test func theCombinedStemsVolumeScalesItsParts() {
    var mix = plain
    mix[0].volume = 0.5
    #expect(gains(mix) == [0.5, 0, 0, 1])
    mix[1].volume = 0.5
    #expect(gains(mix) == [0, 0.25, 0.5, 1])
  }
}

@Suite struct KeyNames {
  @Test func movesKeysBySemitones() {
    #expect(KeyName.shift("E", by: 3) == "G")
    #expect(KeyName.shift("E", by: -5) == "B")
    #expect(KeyName.shift("F#m", by: -1) == "Fm")
    #expect(KeyName.shift("Bb", by: 2) == "C")
    #expect(KeyName.shift("Eb", by: 1) == "E")
    #expect(KeyName.shift("F", by: 1) == "Gb")
    #expect(KeyName.shift("G", by: 1) == "G#")
    #expect(KeyName.shift("G", by: 0) == "G")
    #expect(KeyName.shift("", by: 2) == "")
  }
}
