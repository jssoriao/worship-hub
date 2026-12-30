package dev.jssoriao.worshiphub.music

import java.io.InputStream

/** The check of a chart file the person picked, before it becomes a song's chart. */
object ChartFile {
    /** The server's chart size limit: a church chart is never longer. */
    const val CHURCH_MAX = 200 * 1024

    /** A device chart's limit, the same on both apps. */
    const val DEVICE_MAX = 512 * 1024

    /** Same as [CHURCH_MAX] (older name). */
    const val MAX_BYTES = CHURCH_MAX
    val EXTENSIONS = setOf("pro", "cho", "chordpro", "crd", "txt")

    /**
     * Reads at most `max + 1` bytes of `input`, so a huge file is never held in memory; null means it is longer than `max`.
     */
    fun readBounded(input: InputStream, max: Int = DEVICE_MAX): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (total <= max) {
            val n = input.read(buffer, 0, minOf(buffer.size, max + 1 - total))
            if (n < 0) break
            out.write(buffer, 0, n)
            total += n
        }
        return if (total > max) null else out.toByteArray()
    }

    /** The chart text (line ends as `\n`), or an [IllegalArgumentException] whose message is written for people. */
    fun read(name: String, bytes: ByteArray, max: Int = DEVICE_MAX): String {
        require(name.substringAfterLast('.', "").lowercase() in EXTENSIONS) { "Pick a chart file (.pro, .cho, .chordpro, .crd or .txt)." }
        return text(bytes, max)
    }

    /** The same check for text from anywhere (no file name): see [ChartFileText]. */
    fun text(bytes: ByteArray, max: Int = DEVICE_MAX): String = ChartFileText.validate(bytes, max)
}
