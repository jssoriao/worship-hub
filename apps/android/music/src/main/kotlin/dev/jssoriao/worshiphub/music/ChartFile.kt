package dev.jssoriao.worshiphub.music

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** The check of a chart file the person picked, before it becomes a song's chart. */
object ChartFile {
    /** The server's chart size limit, so a device chart can later be uploaded unchanged. */
    const val MAX_BYTES = 200 * 1024
    val EXTENSIONS = setOf("pro", "cho", "chordpro", "txt")

    /** The chart text, or an [IllegalArgumentException] whose message is written for people. */
    fun read(name: String, bytes: ByteArray): String {
        require(name.substringAfterLast('.', "").lowercase() in EXTENSIONS) { "Pick a chart file (.pro, .cho, .chordpro or .txt)." }
        require(bytes.size <= MAX_BYTES) { "This chart is too long." }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw IllegalArgumentException("This file isn't plain text (UTF-8).")
        }
        require('\u0000' !in text) { "This file isn't plain text." }
        val clean = text.removePrefix("\uFEFF")
        require(clean.isNotBlank()) { "That file is empty." }
        return clean
    }
}
