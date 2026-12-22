package com.fetch.tv.data.mediaserver

/**
 * "Media server quality" (Settings › Media servers): the most a Jellyfin, Emby or Plex server may
 * send, in kbps, or null for Original, the file as it is. A limit has the server transcode what is
 * over it, for a slow connection. Kept per device, as the connection is the device's (#1718).
 */
object ServerQuality {
    /** The limits offered, lowest first; Original (null) comes last. */
    val LIMITS_KBPS: List<Int> = listOf(2_000, 4_000, 8_000, 10_000, 20_000)

    /** [kbps] when it is one of the limits offered; anything else is Original. */
    fun normalized(kbps: Int?): Int? = kbps?.takeIf { it in LIMITS_KBPS }

    /**
     * Whether a file of [bitrateBps] has to be transcoded to stay within [limitKbps]. One whose
     * bitrate the server doesn't say is taken as over any limit.
     */
    fun isOver(bitrateBps: Long?, limitKbps: Int?): Boolean =
        limitKbps != null && (bitrateBps == null || bitrateBps <= 0L || bitrateBps > limitKbps * 1_000L)
}
