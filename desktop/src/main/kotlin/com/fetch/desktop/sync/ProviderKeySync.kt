package com.fetch.desktop.sync

import com.fetch.desktop.data.DesktopSettings
import com.fetch.desktop.data.PrivateFiles
import com.fetch.tv.data.website.FetchProviderKeys
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The API keys typed into Settings (your TMDB key, the MDBList key, the Anime-Skip client id and
 * the IntroDB key), which follow a profile to its other devices through the Fetch website's
 * `/profiles/:id/provider-keys`. They are not in the settings blob, which the website stores
 * readable and shows in its forms: the website keeps these encrypted and gives them only to a
 * paired TV or computer.
 *
 * Sign-ins that renew themselves (Trakt, Simkl, media servers) are not synced: devices sharing
 * one refresh token would sign each other out.
 */
object ProviderKeySync {
    const val TMDB = FetchProviderKeys.TMDB
    const val MDBLIST = FetchProviderKeys.MDBLIST
    const val ANIME_SKIP = FetchProviderKeys.ANIME_SKIP
    const val INTRODB = FetchProviderKeys.INTRODB

    /** The names this app reads and writes. Others on the website (a TV's) are kept as they are. */
    val NAMES = listOf(TMDB, MDBLIST, ANIME_SKIP, INTRODB)

    /** The keys [settings] has, by name; a blank one is left out. */
    fun keysOf(settings: DesktopSettings): Map<String, String> = buildMap {
        fun add(name: String, value: String?) {
            value?.trim()?.takeIf { it.isNotEmpty() }?.let { put(name, it) }
        }
        add(TMDB, settings.tmdbApiKey)
        add(MDBLIST, settings.mdblist.apiKey)
        add(ANIME_SKIP, settings.player.extras.animeSkipClientId)
        add(INTRODB, settings.player.introDbApiKey)
    }

    /** [settings] with each of [NAMES] set from [keys]; a name [keys] lacks is cleared. */
    fun applyTo(settings: DesktopSettings, keys: Map<String, String>): DesktopSettings = settings.copy(
        tmdbApiKey = keys[TMDB],
        mdblist = settings.mdblist.copy(apiKey = keys[MDBLIST].orEmpty()),
        player = settings.player.copy(
            extras = settings.player.extras.copy(animeSkipClientId = keys[ANIME_SKIP].orEmpty()),
            introDbApiKey = keys[INTRODB]
        )
    )

    /** [FetchProviderKeys.merge] for the keys this app has settings for; the TV app merges the same way. */
    fun merge(
        local: Map<String, String>,
        remote: Map<String, String>,
        base: Map<String, String>?,
        remoteReadable: Boolean = true,
    ): FetchProviderKeys.Merged = FetchProviderKeys.merge(local, remote, base, NAMES, remoteReadable)

    fun fingerprint(key: String): String = FetchProviderKeys.fingerprint(key)
}

/**
 * A profile's `synced-keys.json`: the [ProviderKeySync.fingerprint] of each key as the last sync
 * with the website left it, by website address so pairing with another website starts over.
 */
class ProviderKeyBaseStore(private val file: File) {
    @Serializable
    private data class Saved(val server: String = "", val fingerprints: Map<String, String> = emptyMap())

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    /** The fingerprints last synced with [server], or null when there are none. */
    fun load(server: String): Map<String, String>? {
        if (!file.exists()) return null
        val saved = runCatching { json.decodeFromString(Saved.serializer(), file.readText()) }.getOrNull() ?: return null
        return saved.fingerprints.takeIf { saved.server == server }
    }

    fun save(server: String, fingerprints: Map<String, String>) {
        PrivateFiles.writeText(file, json.encodeToString(Saved.serializer(), Saved(server, fingerprints)))
    }
}
