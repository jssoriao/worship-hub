package dev.jssoriao.worshiphub.music
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
/**
 * The text rule for a chart that comes from a file or from paste, the same on both apps: at most [ChartFile.DEVICE_MAX]
 * bytes before decoding, UTF-8, else UTF-16 with a byte order mark, else Latin-1; a NUL is refused; control and format
 * characters (bidi marks, zero-width) are removed except newline, tab and return; empty is refused. Line ends become `\n`.
 */
object ChartFileText {
    /** The cleaned chart text, or an [IllegalArgumentException] whose message is written for people. */
    fun validate(bytes: ByteArray, max: Int = ChartFile.DEVICE_MAX): String {
        require(bytes.size <= max) { "This chart is too long." }
        val text = decode(bytes)
        require('\u0000' !in text) { "This file isn't plain text." }
        val clean = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val type = Character.getType(cp)
            val control = type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
            if (control && cp != '\n'.code && cp != '\t'.code && cp != '\r'.code) continue
            clean.appendCodePoint(cp)
        }
        val result = clean.toString().replace("\r\n", "\n").replace('\r', '\n')
        require(result.isNotBlank()) { "That file is empty." }
        return result
    }
    private val KEY_LINE = Regex("""\{\s*key\s*:\s*([A-G][#b]?m?)\s*\}""", RegexOption.IGNORE_CASE)

    /** The `{key: X}` of a chart, for the song's key (the first one), or null. */
    fun key(text: String): String? = KEY_LINE.find(text)?.groupValues?.get(1)

    private fun decode(bytes: ByteArray): String {
        strict(Charsets.UTF_8, bytes)?.let { return it }
        val b0 = bytes.getOrNull(0)?.toInt()?.and(0xFF)
        val b1 = bytes.getOrNull(1)?.toInt()?.and(0xFF)
        if ((b0 == 0xFF && b1 == 0xFE) || (b0 == 0xFE && b1 == 0xFF)) {
            // the byte order mark picks the order; UTF_16 consumes it
            strict(Charsets.UTF_16, bytes)?.let { return it }
        }
        return String(bytes, Charsets.ISO_8859_1)
    }
    private fun strict(charset: java.nio.charset.Charset, bytes: ByteArray): String? = try {
        charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}
