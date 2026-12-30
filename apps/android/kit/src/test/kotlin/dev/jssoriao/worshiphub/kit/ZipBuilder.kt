package dev.jssoriao.worshiphub.kit

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Builds zips byte by byte, so a test can lie about any field. */
internal object ZipBuilder {
    class Entry(
        val name: String,
        val data: ByteArray,
        val method: Int = 8,
        val flags: Int = 0,
        /** what the headers say instead of the truth */
        val crc: Long? = null,
        val usize: Long? = null,
        val csize: Long? = null,
        val hostByte: Int = 3,
        val attributes: Long = 0,
        /** where the central directory says the entry starts (null: where it is) */
        val offset: Long? = null,
        /** the local header keeps zeros and the sizes follow the data */
        val descriptor: Boolean = false,
        /** the local header's own values when they should differ from the central ones */
        val localCrc: Long? = null,
        val localUsize: Long? = null,
    )

    private fun le16(o: ByteArrayOutputStream, v: Int) {
        o.write(v and 0xFF)
        o.write((v shr 8) and 0xFF)
    }

    private fun le32(o: ByteArrayOutputStream, v: Long) {
        for (i in 0 until 4) o.write(((v shr (8 * i)) and 0xFF).toInt())
    }

    private fun deflate(data: ByteArray): ByteArray {
        val d = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        d.setInput(data)
        d.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (!d.finished()) out.write(buffer, 0, d.deflate(buffer))
        d.end()
        return out.toByteArray()
    }

    class Zip(val bytes: ByteArray, val directoryStart: Int, val eocdStart: Int)

    fun build(entries: List<Entry>, comment: ByteArray = ByteArray(0)): Zip {
        val out = ByteArrayOutputStream()
        val offsets = ArrayList<Long>()
        val packed = ArrayList<Triple<ByteArray, Long, Long>>()
        for (e in entries) {
            offsets.add(out.size().toLong())
            val body = if (e.method == 8) deflate(e.data) else e.data
            val real = CRC32().also { it.update(e.data) }.value
            val crc = e.crc ?: real
            val csize = e.csize ?: body.size.toLong()
            val usize = e.usize ?: e.data.size.toLong()
            packed.add(Triple(body, crc, csize))
            val flags = e.flags or (if (e.descriptor) 8 else 0)
            val nameBytes = e.name.toByteArray(Charsets.UTF_8)
            le32(out, 0x04034b50)
            le16(out, 20)
            le16(out, flags or (1 shl 11))
            le16(out, e.method)
            le16(out, 0)
            le16(out, 0x21)
            if (e.descriptor) {
                le32(out, e.localCrc ?: 0)
                le32(out, 0)
                le32(out, e.localUsize ?: 0)
            } else {
                le32(out, e.localCrc ?: crc)
                le32(out, csize)
                le32(out, e.localUsize ?: usize)
            }
            le16(out, nameBytes.size)
            le16(out, 0)
            out.write(nameBytes)
            out.write(body)
            if (e.descriptor) {
                le32(out, 0x08074b50)
                le32(out, crc)
                le32(out, csize)
                le32(out, usize)
            }
        }
        val directoryStart = out.size()
        entries.forEachIndexed { i, e ->
            val (body, crc, csize) = packed[i]
            val flags = e.flags or (if (e.descriptor) 8 else 0)
            val nameBytes = e.name.toByteArray(Charsets.UTF_8)
            le32(out, 0x02014b50)
            le16(out, (e.hostByte shl 8) or 20)
            le16(out, 20)
            le16(out, flags or (1 shl 11))
            le16(out, e.method)
            le16(out, 0)
            le16(out, 0x21)
            le32(out, crc)
            le32(out, csize)
            le32(out, e.usize ?: e.data.size.toLong())
            le16(out, nameBytes.size)
            le16(out, 0)
            le16(out, 0)
            le16(out, 0)
            le16(out, 0)
            le32(out, e.attributes)
            le32(out, e.offset ?: offsets[i])
            out.write(nameBytes)
            check(body.isNotEmpty() || e.data.isEmpty() || e.method == 0)
        }
        val directorySize = out.size() - directoryStart
        val eocdStart = out.size()
        le32(out, 0x06054b50)
        le16(out, 0)
        le16(out, 0)
        le16(out, entries.size)
        le16(out, entries.size)
        le32(out, directorySize.toLong())
        le32(out, directoryStart.toLong())
        le16(out, comment.size)
        out.write(comment)
        return Zip(out.toByteArray(), directoryStart, eocdStart)
    }

    fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = build(entries.map { Entry(it.first, it.second) }).bytes
}
