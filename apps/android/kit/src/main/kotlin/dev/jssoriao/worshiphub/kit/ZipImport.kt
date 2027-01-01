package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.music.BeatCandidate
import dev.jssoriao.worshiphub.music.BeatChoice
import dev.jssoriao.worshiphub.music.BeatFile
import dev.jssoriao.worshiphub.music.BeatFileChoice
import dev.jssoriao.worshiphub.music.BeatFileResult
import dev.jssoriao.worshiphub.music.ChordsChoice
import dev.jssoriao.worshiphub.music.ChordsFileChoice
import dev.jssoriao.worshiphub.music.ChordsSource
import dev.jssoriao.worshiphub.music.ChartFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.text.Normalizer
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Writes stems into a song's `stems/` folder one by one as `NN.ext`, holding every limit and check. Used by every kind of import. */
internal class StemWriter(private val stemsFolder: File, private val limits: ImportRules.Limits, val budget: ImportBudget) {
    var count = 0
        private set

    /** Copies `input` as the next stem. Returns its file name inside `stems/`. */
    fun copy(ext: String, input: InputStream): String = write(ext) { out ->
        val buffer = ByteArray(MIB.toInt())
        var size = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            size += n
            if (size > limits.maxFileBytes) throw ApiError.Refused("A file is too big (${limits.maxFileBytes / 1_000_000} MB at most).")
            budget.consume(n.toLong())
            out.write(buffer, 0, n)
        }
    }

    /** Lets `fill` write the next stem's bytes (it counts them in the budget itself). */
    fun write(ext: String, fill: (OutputStream) -> Unit): String {
        if (count >= limits.maxStems) throw ApiError.Refused("Too many files (${limits.maxStems} at most).")
        val name = "%02d.%s".format(count + 1, ext.lowercase())
        val target = File(stemsFolder, name)
        stemsFolder.mkdirs()
        target.outputStream().use { fill(it) }
        val head = target.inputStream().use { it.readNBytes(16) }
        if (!ImportRules.looksLike(ext, head)) {
            target.delete()
            throw ApiError.Refused("A file isn't a ${ext.uppercase()} audio file.")
        }
        count++
        return name
    }

    private companion object {
        const val MIB = 1024L * 1024
    }
}

/** What a zip held: its stems (generated file, display name, group, combined) in the order found, a top-level chart, and how many files were left out. */
internal class ZipResult(val stems: List<DeviceLibrary.Entry.Stem>, val chart: String?, val skipped: Int = 0, val beat: BeatFileResult? = null, val chords: ChordsSource? = null)

/**
 * Reads a zip file the way the iOS app does (see docs/native-apps.md, "Zip rules"). Nothing in it is trusted: only the
 * central directory is read, its end record must be the last thing in the file, ZIP64, several disks, encryption and any
 * method but stored and deflate are refused, every local header must say what the central one says, no two entries may
 * overlap, and every inflated byte is counted and checked against the declared size and CRC-32.
 */
internal object ZipImport {
    const val UNREADABLE = "This zip can't be read."
    private const val BAD_NAME = "This zip has a file name that isn't allowed."
    private const val MAX_DIRECTORY = 64 * 1024 * 1024
    private val DRIVE = Regex("""^[A-Za-z]:""")
    private val CHART_EXTENSIONS = setOf("pro", "cho", "chordpro", "crd")

    private class Info(
        val name: String,
        val nameBytes: ByteArray,
        val flags: Int,
        val method: Int,
        val crc: Long,
        val csize: Long,
        val usize: Long,
        val localOffset: Long,
        val hostByte: Int,
        val attributes: Long,
    ) {
        var dataStart = 0L
    }

    private fun refuse(): Nothing = throw ApiError.Refused(UNREADABLE)

    fun extract(zip: File, stemsFolder: File, limits: ImportRules.Limits, budget: ImportBudget): ZipResult {
        try {
            RandomAccessFile(zip, "r").use { raf ->
                val infos = readDirectory(raf, limits)
                return extractAll(raf, infos, stemsFolder, limits, budget)
            }
        } catch (e: ApiError) {
            throw e
        } catch (e: java.io.IOException) {
            throw ApiError.Refused(UNREADABLE)
        } catch (e: ArithmeticException) {
            throw ApiError.Refused(UNREADABLE)
        } catch (e: IndexOutOfBoundsException) {
            throw ApiError.Refused(UNREADABLE)
        }
    }

    // Structure

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, i: Int) = (u16(b, i).toLong()) or (u16(b, i + 2).toLong() shl 16)

    private fun readAt(raf: RandomAccessFile, at: Long, size: Int): ByteArray {
        if (at < 0 || size < 0 || Math.addExact(at, size.toLong()) > raf.length()) refuse()
        val out = ByteArray(size)
        raf.seek(at)
        raf.readFully(out)
        return out
    }

    private fun readDirectory(raf: RandomAccessFile, limits: ImportRules.Limits): List<Info> {
        val length = raf.length()
        if (length < 22 || length > limits.maxZipBytes) refuse()
        val tailLength = minOf(length, 22L + 65535).toInt()
        val tailStart = length - tailLength
        val tail = readAt(raf, tailStart, tailLength)
        var end = -1
        var directoryOffset = 0L
        var directorySize = 0L
        for (i in tailLength - 22 downTo 0) {
            if (u32(tail, i) != 0x06054b50L) continue
            // the comment ends at the file's end, and the directory ends where this record starts
            if (i + 22 + u16(tail, i + 20) != tailLength) continue
            val size = u32(tail, i + 12)
            val offset = u32(tail, i + 16)
            if (offset + size != tailStart + i) continue
            end = i
            directoryOffset = offset
            directorySize = size
            break
        }
        if (end < 0) refuse()
        val disk = u16(tail, end + 4)
        val directoryDisk = u16(tail, end + 6)
        val onDisk = u16(tail, end + 8)
        val total = u16(tail, end + 10)
        if (disk != 0 || directoryDisk != 0 || onDisk != total) refuse()
        // ZIP64 (sentinels or its locator)
        if (total == 0xFFFF || directorySize == 0xFFFFFFFFL || directoryOffset == 0xFFFFFFFFL) refuse()
        val eocdAt = tailStart + end
        if (eocdAt >= 20 && u32(readAt(raf, eocdAt - 20, 4), 0) == 0x07064b50L) refuse()
        if (total > limits.maxZipEntries) throw ApiError.Refused("This zip has too many files.")
        if (directorySize > MAX_DIRECTORY) refuse()
        val directory = readAt(raf, directoryOffset, directorySize.toInt())
        val infos = ArrayList<Info>(total)
        var p = 0
        repeat(total) {
            if (p + 46 > directory.size || u32(directory, p) != 0x02014b50L) refuse()
            val made = u16(directory, p + 4)
            val flags = u16(directory, p + 8)
            val method = u16(directory, p + 10)
            val crc = u32(directory, p + 16)
            val csize = u32(directory, p + 20)
            val usize = u32(directory, p + 24)
            val nameLength = u16(directory, p + 28)
            val extraLength = u16(directory, p + 30)
            val commentLength = u16(directory, p + 32)
            val diskStart = u16(directory, p + 34)
            val attributes = u32(directory, p + 38)
            val localOffset = u32(directory, p + 42)
            val next = p + 46 + nameLength + extraLength + commentLength
            if (next > directory.size) refuse()
            if (csize == 0xFFFFFFFFL || usize == 0xFFFFFFFFL || localOffset == 0xFFFFFFFFL || diskStart != 0) refuse()
            // encrypted (bit 0), strong encryption (bit 6), masked headers (bit 13)
            if (flags and (1 or (1 shl 6) or (1 shl 13)) != 0) refuse()
            if (method != 0 && method != 8) refuse()
            if (method == 0 && csize != usize) refuse()
            val nameBytes = directory.copyOfRange(p + 46, p + 46 + nameLength)
            val name = decodeName(nameBytes, flags)
            infos.add(Info(name, nameBytes, flags, method, crc, csize, usize, localOffset, made shr 8, attributes))
            p = next
        }
        if (p != directory.size) refuse()
        checkLocalHeaders(raf, infos, directoryOffset)
        return infos
    }

    private fun decodeName(bytes: ByteArray, flags: Int): String {
        if (flags and (1 shl 11) == 0) return String(bytes, Charsets.ISO_8859_1)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return try {
            decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            refuse()
        }
    }

    /** Local headers agree with the central ones; data and descriptors stay before the directory and never overlap. */
    private fun checkLocalHeaders(raf: RandomAccessFile, infos: List<Info>, directoryOffset: Long) {
        val ranges = ArrayList<LongArray>(infos.size)
        for (info in infos) {
            val header = readAt(raf, info.localOffset, 30)
            if (u32(header, 0) != 0x04034b50L) refuse()
            if (u16(header, 6) != info.flags || u16(header, 8) != info.method) refuse()
            val nameLength = u16(header, 26)
            val extraLength = u16(header, 28)
            if (nameLength != info.nameBytes.size) refuse()
            if (!readAt(raf, info.localOffset + 30, nameLength).contentEquals(info.nameBytes)) refuse()
            info.dataStart = Math.addExact(Math.addExact(info.localOffset, 30L), (nameLength + extraLength).toLong())
            var end = Math.addExact(info.dataStart, info.csize)
            if (end > directoryOffset) refuse()
            val crc = u32(header, 14)
            val csize = u32(header, 18)
            val usize = u32(header, 22)
            if (info.flags and 8 == 0) {
                if (crc != info.crc || csize != info.csize || usize != info.usize) refuse()
            } else {
                // the sizes may be zero here; they follow the data (12 bytes, with an optional signature in front)
                if ((crc != 0L && crc != info.crc) || (csize != 0L && csize != info.csize) || (usize != 0L && usize != info.usize)) refuse()
                val first = readAt(raf, end, 4)
                val signed = u32(first, 0) == 0x08074b50L
                val descriptor = readAt(raf, end + if (signed) 4 else 0, 12)
                if (u32(descriptor, 0) != info.crc || u32(descriptor, 4) != info.csize || u32(descriptor, 8) != info.usize) refuse()
                end = Math.addExact(end, if (signed) 16L else 12L)
                if (end > directoryOffset) refuse()
            }
            ranges.add(longArrayOf(info.localOffset, end))
        }
        ranges.sortBy { it[0] }
        for (i in 1 until ranges.size) if (ranges[i][0] < ranges[i - 1][1]) refuse()
    }

    // Choosing and writing

    private class Wanted(val info: Info, val dirs: List<String>, val name: String, val ext: String)

    private class Plan(val audio: List<Wanted>, val charts: List<Wanted>, val json: List<Wanted>, val skipped: Int)
    /** Sorts the entries into audio, charts and what is left out (counted); the first of two names that differ only by case stays. */
    private fun classify(infos: List<Info>, budget: ImportBudget?): Plan {
        val seen = HashSet<String>()
        val audio = ArrayList<Wanted>()
        val charts = ArrayList<Wanted>()
        val json = ArrayList<Wanted>()
        var skipped = 0
        for (info in infos) {
            budget?.declare(info.usize)
            val raw = Normalizer.normalize(info.name, Normalizer.Form.NFC)
            val path = raw.replace('\\', '/')
            // a directory is not a file: nothing to report
            if (path.endsWith("/")) continue
            val segments = path.split('/').filter { it.isNotEmpty() }
            if (segments.isEmpty()) continue
            // a symbolic link is never followed or written; a name that could leave the folder is never used: both are skipped
            val link = info.hostByte == 3 && ((info.attributes shr 16) and 0xF000L) == 0xA000L
            val unsafe = link || path.startsWith("/") || DRIVE.containsMatchIn(path) || segments.any { it == ".." } ||
                segments.any { part -> part.length > 255 || part.toByteArray(Charsets.UTF_8).size > 255 || part.any { unusable(it) } }
            if (unsafe || segments.any { it.startsWith(".") || it == "__MACOSX" }) {
                skipped++
                continue
            }
            val file = segments.last()
            val ext = file.substringAfterLast('.', "").lowercase()
            val isAudio = ext in DeviceLibrary.AUDIO_EXTENSIONS
            val isChart = ext in CHART_EXTENSIONS
            val isJson = BeatFile.isCandidate(file)
            if (!isAudio && !isChart && !isJson) {
                skipped++
                continue
            }
            // the same name twice (also by case): the first one stays
            if (!seen.add(segments.joinToString("/").lowercase())) {
                skipped++
                continue
            }
            val clean = segments.map { ImportRules.cleanName(it) }
            if (clean.any { it == null }) {
                skipped++
                continue
            }
            val names = clean.filterNotNull()
            (if (isAudio) audio else if (isJson) json else charts).add(Wanted(info, names.dropLast(1), names.last(), ext))
        }
        return Plan(audio, charts, json, skipped)
    }
    /** One wrapper folder goes when every eligible entry (stems, charts and beat-file candidates) sits in the same top folder. */
    private fun wrapped(plan: Plan): Boolean {
        val top = plan.audio.firstOrNull()?.dirs?.firstOrNull() ?: return false
        return (plan.audio + plan.charts + plan.json).all { it.dirs.firstOrNull() == top }
    }
    /** What a zip holds, from its central directory alone (nothing is inflated): stems, groups, bytes, files left out. */
    fun scan(zip: File, limits: ImportRules.Limits): ImportSummary {
        try {
            RandomAccessFile(zip, "r").use { raf ->
                val plan = classify(readDirectory(raf, limits), null)
                val strip = wrapped(plan)
                val groups = plan.audio.mapNotNull { (if (strip) it.dirs.drop(1) else it.dirs).firstOrNull() }.toSet().size
                val choice = chooseBeat(raf, plan.json, if (strip) 1 else 0, limits)
                val chordsChoice = chooseChords(raf, plan.json, if (strip) 1 else 0, limits)
                val chart = plan.charts.any { (if (strip) it.dirs.drop(1) else it.dirs).isEmpty() }
                return ImportSummary(
                    plan.audio.size, groups, plan.audio.sumOf { it.info.usize }, plan.skipped + choice.second,
                    chart = chart, beat = choice.first.result, chords = chordsChoice.result, warnings = choice.first.warnings + chordsChoice.warnings,
                )
            }
        } catch (e: ApiError) {
            throw e
        } catch (e: java.io.IOException) {
            throw ApiError.Refused(UNREADABLE)
        } catch (e: ArithmeticException) {
            throw ApiError.Refused(UNREADABLE)
        } catch (e: IndexOutOfBoundsException) {
            throw ApiError.Refused(UNREADABLE)
        }
    }
    private fun extractAll(raf: RandomAccessFile, infos: List<Info>, stemsFolder: File, limits: ImportRules.Limits, budget: ImportBudget): ZipResult {
        val plan = classify(infos, budget)
        val audio = plan.audio
        val charts = plan.charts
        var skipped = plan.skipped
        if (audio.isEmpty()) throw ApiError.Refused(DeviceLibrary.NO_AUDIO)
        if (audio.size > limits.maxStems) throw ApiError.Refused("Too many files (${limits.maxStems} at most).")
        // a single wrapper folder around everything goes
        val strip = wrapped(plan)
        fun dirsOf(w: Wanted) = if (strip) w.dirs.drop(1) else w.dirs
        val writer = StemWriter(stemsFolder, limits, budget)
        val stems = audio.map { w ->
            val dirs = dirsOf(w)
            val group = dirs.firstOrNull().orEmpty()
            val file = writer.write(w.ext) { out -> inflate(raf, w.info, out, limits, budget) }
            DeviceLibrary.stem(file, w.name, group)
        }
        val beatChoice = chooseBeat(raf, plan.json, if (strip) 1 else 0, limits)
        val chordsChoice = chooseChords(raf, plan.json, if (strip) 1 else 0, limits)
        skipped += beatChoice.second
        val chartEntry = charts.firstOrNull { dirsOf(it).isEmpty() }
        skipped += charts.size - (if (chartEntry != null) 1 else 0)
        var chart: String? = null
        if (chartEntry != null) {
            if (chartEntry.info.usize > ChartFile.DEVICE_MAX) {
                skipped++
            } else {
                val bytes = ByteArrayOutputStream()
                inflate(raf, chartEntry.info, bytes, limits, budget)
                chart = runCatching { ChartFile.text(bytes.toByteArray(), ChartFile.DEVICE_MAX) }.getOrNull()
                if (chart == null) skipped++
            }
        }
        return ZipResult(stems, chart, skipped, beatChoice.first.result, chordsChoice.source)
    }
    /**
     * The zip's beat file: a .json at the top level or in its top-level `stems` folder (after a single wrapper folder), told apart by content. Returns the
     * choice and how many .json files were left out (in other folders, or over the beat-file size cap).
     */
    private fun chooseBeat(raf: RandomAccessFile, json: List<Wanted>, strip: Int, limits: ImportRules.Limits): Pair<BeatChoice, Int> {
        val candidates = candidatesOf(raf, json, strip, limits)
        return BeatFileChoice.choose(candidates, useFileDuration = false) to (json.size - candidates.size)
    }

    /** The zip's chords file (and its key file), from the same .json candidates. */
    private fun chooseChords(raf: RandomAccessFile, json: List<Wanted>, strip: Int, limits: ImportRules.Limits): ChordsChoice =
        ChordsFileChoice.choose(candidatesOf(raf, json, strip, limits))

    /** The .json files in a place a beat or chords file may be (top level or `stems`), small enough, read into memory on demand. */
    private fun candidatesOf(raf: RandomAccessFile, json: List<Wanted>, strip: Int, limits: ImportRules.Limits): List<BeatCandidate> {
        val places = json.filter { BeatFileChoice.isPlace(it.dirs.drop(strip)) }
        return places.filter { it.info.usize <= BeatFile.MAX_BYTES }.map { w ->
            BeatCandidate(w.dirs.drop(strip) + w.name, w.info.usize) {
                // the bytes go to memory only, counted by their own budget (not the import's)
                val out = ByteArrayOutputStream()
                val own = ImportBudget(Long.MAX_VALUE, 0, File("."), { Long.MAX_VALUE })
                runCatching { inflate(raf, w.info, out, limits, own) }.map { out.toByteArray() }.getOrNull()
            }
        }
    }

    /** A character a name may not hold: control and format characters (bidi marks, zero-width). */
    private fun unusable(c: Char): Boolean {
        val type = Character.getType(c)
        return type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
    }
    /** Writes one entry's bytes to `out`: counted as they come out, stopped at the declared size, CRC-32 checked. */
    private fun inflate(raf: RandomAccessFile, info: Info, out: OutputStream, limits: ImportRules.Limits, budget: ImportBudget) {
        if (info.usize > limits.maxFileBytes) throw ApiError.Refused("A file is too big (${limits.maxFileBytes / 1_000_000} MB at most).")
        raf.seek(info.dataStart)
        val crc = CRC32()
        var remaining = info.csize
        var produced = 0L
        val input = ByteArray(32 * 1024)
        val output = ByteArray(64 * 1024)
        fun emit(n: Int) {
            produced += n
            if (produced > info.usize) refuse()
            budget.consume(n.toLong())
            crc.update(output, 0, n)
            out.write(output, 0, n)
        }
        if (info.method == 0) {
            while (remaining > 0) {
                val n = raf.read(output, 0, minOf(output.size.toLong(), remaining).toInt())
                if (n <= 0) refuse()
                remaining -= n
                emit(n)
            }
        } else {
            val inflater = Inflater(true)
            try {
                while (!inflater.finished()) {
                    if (inflater.needsInput()) {
                        if (remaining <= 0) refuse()
                        val n = raf.read(input, 0, minOf(input.size.toLong(), remaining).toInt())
                        if (n <= 0) refuse()
                        remaining -= n
                        inflater.setInput(input, 0, n)
                    }
                    val n = try {
                        inflater.inflate(output)
                    } catch (_: DataFormatException) {
                        refuse()
                    }
                    if (n > 0) emit(n) else if (inflater.needsDictionary() || (!inflater.needsInput() && !inflater.finished())) refuse()
                }
                // every byte of the entry was used
                if (remaining != 0L || inflater.remaining != 0) refuse()
            } finally {
                inflater.end()
            }
        }
        if (produced != info.usize || crc.value != info.crc) refuse()
    }
}
