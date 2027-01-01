import Testing
@testable import WorshipHubMusic
private func at(_ text: String, _ offset: Int) -> String.Index { text.index(text.startIndex, offsetBy: offset) }
@Suite struct ChartEditTextTests {
  @Test func cueFormats() {
    #expect(ChartEditText.cue(0) == "{cue: 0:00.0}")
    #expect(ChartEditText.cue(5.04) == "{cue: 0:05.0}")
    #expect(ChartEditText.cue(65.3) == "{cue: 1:05.3}")
    // a minute boundary rounds up to the next minute, never 0:60.0
    #expect(ChartEditText.cue(59.96) == "{cue: 1:00.0}")
    #expect(ChartEditText.cue(3599.9) == "{cue: 59:59.9}")
    #expect(ChartEditText.cue(-4) == "{cue: 0:00.0}")
    #expect(ChartEditText.cue(.nan) == "{cue: 0:00.0}")
    #expect(ChartEditText.cue(59.96) == "{cue: 1:00.0}")
  }
  @Test func keysAndKeyChange() {
    #expect(ChartEditText.keyChange("A") == "{key: A}")
    #expect(ChartEditText.keys.count == 24 && Set(ChartEditText.keys).count == 24)
  }
  @Test func verseHeadingsAreNumbered() {
    #expect(ChartEditText.heading("Verse", in: "") == "{comment: Verse 1}")
    #expect(ChartEditText.heading("Verse", in: "{comment: Verse 1}\n{start_of_verse: Verse 2}\n{comment: Chorus}") == "{comment: Verse 3}")
    #expect(ChartEditText.heading("Chorus", in: "{comment: Chorus}") == "{comment: Chorus}")
  }
  @Test func insertLine() {
    let start = ChartEditText.insertLine("{x}", into: "ab\ncd", replacing: at("ab\ncd", 3)..<at("ab\ncd", 3))
    #expect(start.text == "ab\n{x}\ncd" && start.text[start.cursor...] == "cd")
    let mid = ChartEditText.insertLine("{x}", into: "abcd", replacing: at("abcd", 2)..<at("abcd", 2))
    #expect(mid.text == "ab\n{x}\ncd" && mid.text[mid.cursor...] == "cd")
    let end = ChartEditText.insertLine("{x}", into: "ab", replacing: at("ab", 2)..<at("ab", 2))
    #expect(end.text == "ab\n{x}\n" && end.cursor == end.text.endIndex)
    let sel = ChartEditText.insertLine("{x}", into: "abcd", replacing: at("abcd", 1)..<at("abcd", 3))
    #expect(sel.text == "a\n{x}\nd" && sel.text[sel.cursor...] == "d")
  }
  @Test func insertChord() {
    let empty = ChartEditText.insertChord(into: "ab", replacing: at("ab", 1)..<at("ab", 1))
    #expect(empty.text == "a[]b" && empty.text[empty.cursor...] == "]b")
    let wrap = ChartEditText.insertChord(into: "aGb", replacing: at("aGb", 1)..<at("aGb", 2))
    #expect(wrap.text == "a[G]b" && wrap.text[wrap.cursor...] == "b")
  }
  @Test func cursorCountsCharactersNotBytes() {
    let text = "👨‍👩‍👧é\u{0301}x"
    let r = at(text, 2)..<at(text, 2)
    let out = ChartEditText.insertChord(into: text, replacing: r)
    #expect(out.text == "👨‍👩‍👧é\u{0301}[]x" && out.text[out.cursor...] == "]x")
    let line = ChartEditText.insertLine("{x}", into: text, replacing: at(text, 1)..<at(text, 1))
    #expect(line.text[line.cursor...] == "é\u{0301}x")
  }
  @Test func templateParses() {
    let text = ChartEditText.template(title: "My Song}\nX", key: "d")
    let chart = Chart.parse(text)
    #expect(chart.title == "My Song X" && chart.key == "D")
    #expect(!ChartText.isPlain(text))
    #expect(Chart.parse(ChartEditText.template(title: "T", key: "zz")).key == "")
    #expect(!ChartEditText.template(title: "T", key: nil).contains("{key"))
  }
}
