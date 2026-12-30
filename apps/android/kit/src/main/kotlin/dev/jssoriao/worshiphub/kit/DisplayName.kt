package dev.jssoriao.worshiphub.kit

import java.text.BreakIterator
import java.text.Normalizer

/**
 * Names shown to people (titles, stem names): NFC, control and format characters (bidi marks, zero-width) removed, white
 * space collapsed and trimmed, at most 100 grapheme clusters and 255 UTF-8 bytes. Empty falls back.
 */
object DisplayName {
    const val MAX_CLUSTERS = 100
    const val MAX_BYTES = 255

    fun clean(raw: String, fallback: String = "Untitled"): String {
        val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val text = StringBuilder()
        var lastSpace = true
        var i = 0
        while (i < nfc.length) {
            val cp = nfc.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                if (!lastSpace) text.append(' ')
                lastSpace = true
                continue
            }
            val type = Character.getType(cp)
            if (type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() || type == Character.SURROGATE.toInt() ||
                type == Character.UNASSIGNED.toInt() || type == Character.PRIVATE_USE.toInt()
            ) {
                continue
            }
            text.appendCodePoint(cp)
            lastSpace = false
        }
        return limit(text.toString().trim()).trim().ifEmpty { fallback }
    }

    private fun limit(text: String): String {
        val breaks = BreakIterator.getCharacterInstance()
        breaks.setText(text)
        var end = 0
        var clusters = 0
        var bytes = 0
        var start = 0
        while (true) {
            val next = breaks.next()
            if (next == BreakIterator.DONE) break
            val size = text.substring(start, next).toByteArray(Charsets.UTF_8).size
            if (clusters + 1 > MAX_CLUSTERS || bytes + size > MAX_BYTES) break
            clusters++
            bytes += size
            end = next
            start = next
        }
        return text.substring(0, end)
    }
}
