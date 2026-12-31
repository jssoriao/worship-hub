import Testing
@testable import WorshipHubMusic
@Suite struct ChartTextKind {
  @Test func chordNamesAreStrict() {
    for good in ["C", "G", "Am7", "F#m", "Bb", "Dsus4", "Gadd9", "C/E", "Cmaj7", "E7(#9)", "1", "4", "b7", "5m"] { #expect(Chords.isChord(good), "\(good)") }
    for bad in ["Chorus", "Bridge", "Verse 1", "Intro", "Dm Gm", "", "Amazing", "X", "H", "Cm7 x2"] { #expect(!Chords.isChord(bad), "\(bad)") }
  }
  @Test func plainOrChordPro() {
    #expect(ChartText.isPlain("[Verse 1]\nG      C\nLa la la\n[Chorus]\nSong words"))
    #expect(ChartText.isPlain("[Chorus]"))
    #expect(!ChartText.isPlain("[G]Made [C]up words"))
    #expect(!ChartText.isPlain("{title: X}\nwords"))
    #expect(ChartText.isPlain("just words\nmore words"))
  }
  @Test func summaryCountsParsedChordsOnly() {
    #expect(ChartText.summary("[Verse 1]\nwords") == "Plain text: shown as typed")
    #expect(ChartText.summary("{key: G}\n{comment: Verse}\n[G]La [C]la\n[G]La") == "3 chords, 1 section, key G")
  }
}
