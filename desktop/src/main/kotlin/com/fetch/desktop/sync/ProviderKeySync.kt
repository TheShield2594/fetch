package com.fetch.desktop.sync

import com.fetch.desktop.data.DesktopSettings
import com.fetch.desktop.data.PrivateFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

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
    const val TMDB = "tmdb_api_key"
    const val MDBLIST = "mdblist_api_key"
    const val ANIME_SKIP = "animeskip_client_id"
    const val INTRODB = "introdb_api_key"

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

    /**
     * What a sync leaves on each side. [local] is this computer's keys afterwards, [remote] the
     * whole map to save on the website when [push] is true, and [base] what to remember for the
     * next merge.
     */
    data class Merged(val local: Map<String, String>, val remote: Map<String, String>, val push: Boolean, val base: Map<String, String>)

    /**
     * Merges this computer's keys with the website's, one name at a time. [base] holds the
     * [fingerprint] of each key as the last sync left it, or is null when this profile has never
     * synced its keys (a new device, or one from before keys synced):
     *
     * - A key changed or cleared here since the last sync goes to the website.
     * - One left alone here takes the website's, which clears it when it was removed elsewhere.
     * - On a first sync nothing is cleared: the website's keys win where it has them, and this
     *   computer's fill in the rest.
     *
     * [remoteReadable] false means the website couldn't decrypt what it holds (its encryption key
     * changed): that is not "every key was removed", so this computer keeps its keys and saves
     * them again.
     */
    fun merge(
        local: Map<String, String>,
        remote: Map<String, String>,
        base: Map<String, String>?,
        remoteReadable: Boolean = true,
    ): Merged {
        val theirs = if (remoteReadable) remote else emptyMap()
        val known = if (remoteReadable) base else null
        val result = NAMES.mapNotNull { name ->
            val mine = local[name]
            val changedHere = if (known == null) name !in theirs else mine?.let(::fingerprint) != known[name]
            (if (changedHere) mine else theirs[name])?.let { name to it }
        }.toMap()
        val saved = theirs.filterKeys { it !in NAMES } + result
        return Merged(
            local = result,
            remote = saved,
            push = saved != theirs || !remoteReadable && saved.isNotEmpty(),
            base = result.mapValues { fingerprint(it.value) },
        )
    }

    /** SHA-256 of [key], so what was last synced can be compared without a second copy of the keys on disk. */
    fun fingerprint(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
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
