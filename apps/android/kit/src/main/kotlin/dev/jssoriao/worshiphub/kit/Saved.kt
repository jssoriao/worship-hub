package dev.jssoriao.worshiphub.kit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * What the app keeps of the API's small answers (the song list, services, charts, stem manifests), so a screen shows at
 * once, also with no network, and is refreshed quietly. One file per answer in a folder the system does not clear. Song
 * files keep the server's ETag, so a refresh that finds nothing new downloads nothing (304).
 */
class SavedStore(private val root: File) {
    @Serializable
    private data class Meta(val etag: String? = null, val savedAt: Long)

    private val json = Json { ignoreUnknownKeys = true }

    private fun safe(key: String) = key.replace("/", "__").replace(":", "_")
    private fun dataFile(key: String) = File(root, safe(key) + ".data")
    private fun metaFile(key: String) = File(root, safe(key) + ".meta")

    @Synchronized
    fun data(key: String): ByteArray? = dataFile(key).takeIf { it.exists() }?.readBytes()

    @Synchronized
    fun etag(key: String): String? = runCatching { json.decodeFromString<Meta>(metaFile(key).readText()).etag }.getOrNull()

    /** When an answer was saved (null: never), milliseconds since 1970. */
    @Synchronized
    fun savedAt(key: String): Long? = runCatching { json.decodeFromString<Meta>(metaFile(key).readText()).savedAt }.getOrNull()

    @Synchronized
    fun save(key: String, data: ByteArray, etag: String? = null) {
        root.mkdirs()
        write(dataFile(key), data)
        write(metaFile(key), json.encodeToString(Meta.serializer(), Meta(etag, System.currentTimeMillis())).toByteArray())
    }

    fun <T> value(serializer: KSerializer<T>, key: String): T? = data(key)?.let { runCatching { json.decodeFromString(serializer, it.decodeToString()) }.getOrNull() }

    fun <T> save(serializer: KSerializer<T>, key: String, value: T) = save(key, json.encodeToString(serializer, value).toByteArray())

    @Synchronized
    fun remove(key: String) {
        dataFile(key).delete()
        metaFile(key).delete()
    }

    @Synchronized
    fun removeAll() {
        root.deleteRecursively()
    }

    /** A saved song file, for the storage screen. */
    data class SavedFile(val path: String, val bytes: Long, val savedAt: Long)

    /** Every saved song file, by song. */
    @Synchronized
    fun songFiles(): Map<String, List<SavedFile>> {
        val out = mutableMapOf<String, MutableList<SavedFile>>()
        for (f in root.listFiles().orEmpty()) {
            if (!f.name.startsWith("file__") || !f.name.endsWith(".data")) continue
            // file__<songId>__<path with / as __>.data
            val rest = f.name.removePrefix("file__").removeSuffix(".data")
            val songId = rest.substringBefore("__")
            val path = rest.substringAfter("__").replace("__", "/")
            val key = fileKey(songId, path)
            out.getOrPut(songId) { mutableListOf() }.add(SavedFile(path, f.length(), savedAt(key) ?: f.lastModified()))
        }
        return out
    }

    /** One song's saved files, gone. */
    @Synchronized
    fun removeSong(songId: String) {
        // a device song has no saved church files
        if (DeviceId.looksLikeDevice(songId)) return
        for (f in root.listFiles().orEmpty()) if (f.name.startsWith("file__${songId}__")) f.delete()
    }

    /**
     * A church's saved answers gone: everything kept under `<church>/` and the saved files of the songs in `songIds` (song ids are
     * per church row, so another church's copy of the same recording is not touched).
     */
    @Synchronized
    fun removeChurch(churchId: String, songIds: Collection<String>) {
        val prefix = safe(prefix(churchId))
        for (f in root.listFiles().orEmpty()) if (f.name.startsWith(prefix)) f.delete()
        songIds.forEach(::removeSong)
    }
    private fun prefix(churchId: String) = SavedKey.prefix(churchId)
    private fun write(file: File, data: ByteArray) {
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(data)
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    companion object {
        /** Where a song file's copy is kept: song files are the same in every church (song ids are unique). */
        fun fileKey(songId: String, path: String) = "file/$songId/$path"
    }

    // Song files

    /** The saved copy of a song file (`chart.pro`, `analysis.json`, `stems/manifest.json`), if any. */
    fun file(songId: String, path: String): ByteArray? = data(fileKey(songId, path))

    /**
     * Asks the server for a song file, with the saved ETag: 304 keeps the saved copy, 404 forgets it (null), 200 saves
     * the new one. Throws [ApiError.Offline] with no network.
     */
    suspend fun refreshFile(api: WorshipHub, songId: String, path: String, guard: () -> Boolean = { true }): ByteArray? = withContext(Dispatchers.IO) {
        DeviceId.refuseNetwork(songId)
        // `guard` says whether the library this was asked for is still the one on screen: checked before the request and before the write
        if (!guard()) throw CancellationException("The library changed")
        val key = fileKey(songId, path)
        val request = Request.Builder().url(api.songFileUrl(songId, path)).apply { etag(key)?.let { header("If-None-Match", it) } }.build()
        val seen = api.sessionEpoch()
        try {
            api.http.newCall(request).execute().use {
                val type = it.header("Content-Type")
                when (it.code) {
                    200 -> it.body.bytes().also { bytes ->
                        // not the file (a captive page, a redirect, a wrong shape): nothing is replaced, it counts as offline
                        if (!FileAnswer.keepable(path, type, bytes, it.request.url == request.url)) throw ApiError.Unreachable
                        if (!guard()) throw CancellationException("The library changed")
                        save(key, bytes, it.header("ETag"))
                    }
                    304 -> data(key)
                    404 -> {
                        // only our Worker's own "not found" says the file is gone
                        if (!FileAnswer.isGone(type, it.peekBody(4096).string())) throw ApiError.Unreachable
                        if (!guard()) throw CancellationException("The library changed")
                        remove(key)
                        null
                    }
                    else -> throw api.fileFailure(it.code, type, it.peekBody(4096).string(), seen)
                }
            }
        } catch (e: IOException) {
            throw e.asApiError()
        }
    }
}
