package dev.jssoriao.worshiphub.kit

import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** Writes stems into a song's `stems/` folder one by one, holding every limit and check. Used by every kind of import. */
internal class StemWriter(private val stemsFolder: File, private val limits: ImportRules.Limits) {
    /** a stem written: its path inside `stems/` and the folder names above it */
    class Written(val dirs: List<String>, val name: String) {
        val path: String get() = (dirs + name).joinToString("/")
    }

    private val taken = HashMap<String, MutableList<String>>()
    private var total = 0L
    var count = 0
        private set

    /** Writes `input` as `dirs/name` (already cleaned names). Returns where it went. */
    fun write(dirs: List<String>, name: String, input: InputStream): Written {
        if (count >= limits.maxStems) throw ApiError.Refused("Too many files (${limits.maxStems} at most).")
        val siblings = taken.getOrPut(dirs.joinToString("/").lowercase()) { mutableListOf() }
        val unique = ImportRules.uniqueName(name, siblings)
        val target = File(File(stemsFolder, dirs.joinToString("/")), unique)
        // nothing leaves the song's folder, whatever the names were
        if (!target.canonicalPath.startsWith(stemsFolder.canonicalPath + File.separator)) throw ApiError.Refused("That file name can't be used.")
        target.parentFile.mkdirs()
        var size = 0L
        target.outputStream().use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                size += n
                total += n
                if (size > limits.maxFileBytes) throw ApiError.Refused("A file is too big (${limits.maxFileBytes / MIB} MB at most).")
                if (total > limits.maxTotalBytes) throw ApiError.Refused("This song is too big (${limits.maxTotalBytes / MIB} MB at most).")
                out.write(buffer, 0, n)
            }
        }
        val head = target.inputStream().use { it.readNBytes(16) }
        if (!ImportRules.looksLike(unique.substringAfterLast('.', ""), head)) {
            target.delete()
            throw ApiError.Refused("\"$unique\" isn't a ${unique.substringAfterLast('.').uppercase()} audio file.")
        }
        siblings.add(unique)
        count++
        return Written(dirs, unique)
    }

    private companion object {
        const val MIB = 1024L * 1024
    }
}

/**
 * Reads a zip in one pass and writes its audio into a song's `stems/` folder. Nothing in the zip is trusted: a name that
 * could leave the folder aborts the import, every file is a plain file, sizes are counted as they are written (a header
 * can lie), and the number of entries, files and folder levels is limited. Folders become the stem's group.
 */
internal object ZipImport {
    const val UNREADABLE = "This zip can't be read."

    /** What was written, in the order found. `stems` is the (empty) folder to fill. */
    fun extract(input: InputStream, stems: File, limits: ImportRules.Limits): List<StemWriter.Written> {
        val writer = StemWriter(stems, limits)
        val written = ArrayList<StemWriter.Written>()
        var entries = 0
        var inflated = 0L
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (++entries > limits.maxZipEntries) throw ApiError.Refused("This zip has too many files.")
                    if (unsafe(entry.name)) throw ApiError.Refused("This zip has a file name that isn't allowed.")
                    val segments = entry.name.split('/').filter { it.isNotEmpty() }
                    val name = segments.lastOrNull()
                    val dirs = segments.dropLast(1)
                    val keep = !entry.isDirectory && name != null && segments.none { it.startsWith(".") || it == "__MACOSX" } &&
                        DeviceLibrary.isAudio(name) && dirs.size <= limits.maxDepth + 1
                    if (!keep) {
                        // read and count what is skipped too: a bomb need not be audio
                        inflated += drain(zip, limits.maxTotalBytes - inflated)
                        continue
                    }
                    val cleanDirs = dirs.map { ImportRules.cleanName(it) ?: throw ApiError.Refused("This zip has a file name that isn't allowed.") }
                    val cleanName = ImportRules.cleanName(name!!) ?: throw ApiError.Refused("This zip has a file name that isn't allowed.")
                    written.add(writer.write(cleanDirs, cleanName, zip))
                }
            }
        } catch (e: ApiError) {
            throw e
        } catch (e: ZipException) {
            throw ApiError.Refused(UNREADABLE)
        } catch (e: EOFException) {
            throw ApiError.Refused(UNREADABLE)
        } catch (e: IllegalArgumentException) {
            // a name that is not valid text
            throw ApiError.Refused(UNREADABLE)
        }
        return settle(written, stems, limits)
    }

    /** Names that could write outside the folder, or are not names. */
    private fun unsafe(name: String): Boolean =
        name.contains('\u0000') || name.startsWith("/") || name.contains('\\') || Regex("""^[A-Za-z]:""").containsMatchIn(name) ||
            name.split('/').any { it == ".." }

    private fun drain(zip: InputStream, room: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var n = 0L
        while (true) {
            val r = zip.read(buffer)
            if (r < 0) return n
            n += r
            if (n > room) throw ApiError.Refused("This zip is too big.")
        }
    }

    /**
     * A single wrapper folder (every file under one top folder) is removed, so a zipped folder imports like a folder; files
     * deeper than the allowed levels are dropped.
     */
    private fun settle(written: List<StemWriter.Written>, stems: File, limits: ImportRules.Limits): List<StemWriter.Written> {
        var files = written
        val top = files.firstOrNull()?.dirs?.firstOrNull()
        if (top != null && files.all { it.dirs.firstOrNull() == top }) {
            // out of the way first: a folder inside may carry the wrapper's own name
            val aside = File(stems.parentFile, "wrapper")
            if (!File(stems, top).renameTo(aside)) throw ApiError.Refused(UNREADABLE)
            files = files.map { w ->
                val moved = StemWriter.Written(w.dirs.drop(1), w.name)
                val to = File(File(stems, moved.dirs.joinToString("/")), moved.name)
                to.parentFile.mkdirs()
                if (!File(aside, moved.path).renameTo(to)) throw ApiError.Refused(UNREADABLE)
                moved
            }
            aside.deleteRecursively()
        }
        val (kept, deep) = files.partition { it.dirs.size <= limits.maxDepth }
        deep.forEach { File(stems, it.path).delete() }
        stems.walkBottomUp().filter { it.isDirectory && it != stems && it.list().isNullOrEmpty() }.forEach { it.delete() }
        return kept
    }
}
