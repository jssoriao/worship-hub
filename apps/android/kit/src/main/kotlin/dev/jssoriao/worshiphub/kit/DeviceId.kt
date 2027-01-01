package dev.jssoriao.worshiphub.kit

/**
 * The id of a song that lives on this device: `dev_` and exactly 24 characters of `0-9a-z` (checked with a loop, as on iOS).
 * The folder name is the identity. A device id is never sent to the server.
 */
object DeviceId {
    const val PREFIX = "dev_"
    private const val LENGTH = 24

    fun isValid(id: String): Boolean {
        if (id.length != PREFIX.length + LENGTH || !id.startsWith(PREFIX)) return false
        for (i in PREFIX.length until id.length) {
            val c = id[i]
            if (c !in '0'..'9' && c !in 'a'..'z') return false
        }
        return true
    }

    /** Anything that starts with `dev_` (valid or not) belongs to the device and must never reach the network. */
    fun looksLikeDevice(id: String): Boolean = id.startsWith(PREFIX)

    /** Throws before any request is made when `songId` is a device song's (or looks like one). */
    fun refuseNetwork(songId: String) {
        if (looksLikeDevice(songId)) throw ApiError.Refused("This song is only on this device.")
    }
}
