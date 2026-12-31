package com.fetch.tv.kit

import com.fetch.tv.data.mediaserver.ServerQuality
import com.fetch.tv.data.website.FetchProviderKeys
import com.fetch.tv.data.website.device.DeviceFiles
import com.fetch.tv.data.website.device.DeviceProfile
import com.fetch.tv.data.website.device.DeviceSecrets
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The synced settings a profile changes on this Apple TV while it isn't signed in to a Fetch
 * website, as the Android TV keeps its settings on the TV until it pairs: the same
 * `{"features":{...}}` document the website holds, one per profile. Paired, the website's
 * settings are used and these are left as they are (they come back if the Apple TV signs out).
 */
internal class DeviceSettingsStore(private val files: DeviceFiles) {
    private val json = Json { ignoreUnknownKeys = true }

    /** [slot]'s settings, or null when none were changed here. */
    fun read(slot: Int): JsonObject? = files.read(path(slot))?.let {
        try {
            json.parseToJsonElement(it) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    /** Changes [slot]'s settings; false when the Apple TV didn't keep them (no space left). */
    fun edit(slot: Int, change: (JsonObject) -> JsonObject): Boolean {
        val changed = change(read(slot) ?: JsonObject(emptyMap())).toString()
        files.write(path(slot), changed)
        return files.read(path(slot)) == changed
    }

    private fun path(slot: Int) = DeviceProfile.folderOf(slot) + FILE

    companion object {
        const val FILE = "device-settings.json"
    }
}

/**
 * The API keys (TMDB, MDBList, Anime-Skip; [com.fetch.tv.data.website.FetchProviderKeys]) typed
 * on this Apple TV for a profile while it isn't signed in to a Fetch website, kept in the
 * Keychain. Paired, the profile's keys are the website's.
 */
internal class DeviceProviderKeys(private val secrets: DeviceSecrets) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), String.serializer())

    fun read(slot: Int): Map<String, String> = secrets.read(key(slot))?.let {
        try {
            json.decodeFromString(serializer, it)
        } catch (_: Exception) {
            null
        }
    }.orEmpty()

    /** Sets [name] to [value]; blank removes it. */
    fun set(slot: Int, name: String, value: String) {
        val keys = (read(slot) - name) + (value.trim().takeIf { it.isNotEmpty() }?.let { mapOf(name to it) } ?: emptyMap())
        secrets.write(key(slot), if (keys.isEmpty()) null else json.encodeToString(serializer, keys))
    }

    private fun key(slot: Int) = "device.provider-keys.$slot"
}

/** The API keys a profile can type on the Apple TV ([FetchKit.setProviderKey]), by their website names. */
object ProviderKeyNames {
    val TMDB = FetchProviderKeys.TMDB
    val MDBLIST = FetchProviderKeys.MDBLIST
    val ANIME_SKIP = FetchProviderKeys.ANIME_SKIP

    internal val ALL = setOf(TMDB, MDBLIST, ANIME_SKIP)
}

/**
 * Settings › Advanced's addon timeout, kept for the whole Apple TV as the Android TV keeps it
 * for the whole device (`AddonTimeoutPreferences`).
 */
internal class AddonTimeoutStore(private val files: DeviceFiles) {
    private val json = Json { ignoreUnknownKeys = true }

    fun read(): com.fetch.tv.core.streams.AddonTimeout = files.read(FILE)?.let {
        try {
            json.decodeFromString(com.fetch.tv.core.streams.AddonTimeout.serializer(), it)
        } catch (_: Exception) {
            null
        }
    } ?: com.fetch.tv.core.streams.AddonTimeout()

    fun write(value: com.fetch.tv.core.streams.AddonTimeout) {
        files.write(FILE, json.encodeToString(com.fetch.tv.core.streams.AddonTimeout.serializer(), value))
    }

    companion object {
        const val FILE = "addon-timeout.json"
    }
}

/** "Media server quality" ([ServerQuality]), kept for the whole Apple TV as the Android TV keeps it. */
internal class ServerQualityStore(private val files: DeviceFiles) {
    /** The limit in kbps; null for Original. */
    fun read(): Int? = ServerQuality.normalized(files.read(FILE)?.trim()?.toIntOrNull())

    fun write(kbps: Int?) = files.write(FILE, ServerQuality.normalized(kbps)?.toString())

    companion object {
        const val FILE = "media-server-quality"
    }
}
