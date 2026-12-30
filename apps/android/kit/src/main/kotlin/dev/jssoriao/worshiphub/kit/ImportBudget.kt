package dev.jssoriao.worshiphub.kit

import java.io.File

/**
 * What one import may take: a total number of bytes and the free space that must be left. Every copy (a folder's files,
 * picked files, a zip's copy, each inflated byte) goes through [consume]. Sizes a source reports are only hints
 * ([declare]); the bytes really written are what count. Unknown free space refuses.
 */
class ImportBudget(
    private val maxTotal: Long,
    private val margin: Long,
    private val where: File,
    private val free: () -> Long = { nearestExisting(where).usableSpace },
) {
    var used = 0L
        private set
    private var declared = 0L

    /** A size the source says it has (a zip entry's header, a document's length): refuses a total over the limit early. */
    fun declare(bytes: Long) {
        if (bytes < 0) return
        declared = try {
            Math.addExact(declared, bytes)
        } catch (_: ArithmeticException) {
            throw tooBig()
        }
        if (declared > maxTotal) throw tooBig()
    }

    /** `n` bytes are about to be written. */
    fun consume(n: Long) {
        require(n >= 0)
        used = try {
            Math.addExact(used, n)
        } catch (_: ArithmeticException) {
            throw tooBig()
        }
        if (used > maxTotal) throw tooBig()
        val space = free()
        // the bytes already written are gone from the free space: only this chunk is still to come
        if (space <= 0 || space - n < margin) throw ApiError.Refused(NO_SPACE)
    }

    /** Counts bytes already written (a zip's cache copy) against the total, without a space check: they are gone from the free space. */
    fun seed(bytes: Long) {
        require(bytes >= 0)
        used = try {
            Math.addExact(used, bytes)
        } catch (_: ArithmeticException) {
            throw tooBig()
        }
        if (used > maxTotal) throw tooBig()
    }
    /** Checks the space for a known size before anything is written. */
    fun reserve(bytes: Long) {
        if (bytes <= 0) return
        val space = free()
        if (space <= 0 || space - bytes < margin) throw ApiError.Refused(NO_SPACE)
    }

    private fun tooBig() = ApiError.Refused("This is too big (${maxTotal / (1024 * 1024 * 1024)} GB at most).")

    companion object {
        const val NO_SPACE = "There isn't enough space on this device."

        fun nearestExisting(file: File): File {
            var f: File? = file
            while (f != null && !f.exists()) f = f.parentFile
            return f ?: file
        }
    }
}
