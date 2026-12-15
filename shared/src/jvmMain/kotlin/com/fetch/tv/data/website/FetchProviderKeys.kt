package com.fetch.tv.data.website

import java.security.MessageDigest

/**
 * The API keys typed into a device (a TMDB key, the MDBList key, the Anime-Skip client id, the
 * IntroDB key), which follow a profile to its other devices through the Fetch website's
 * `/profiles/:id/provider-keys`. They are not in the settings blob, which the website stores
 * readable and shows in its forms: the website keeps these encrypted and gives them only to a
 * paired TV or computer.
 *
 * Sign-ins that renew themselves (Trakt, Simkl, media servers) are not synced: devices sharing
 * one refresh token would sign each other out.
 *
 * The TV and the desktop app merge the same way, so the rules live here.
 */
object FetchProviderKeys {
    const val TMDB = "tmdb_api_key"
    const val MDBLIST = "mdblist_api_key"
    const val ANIME_SKIP = "animeskip_client_id"
    const val INTRODB = "introdb_api_key"

    /**
     * What a sync leaves on each side. [local] is this device's keys afterwards, [remote] the
     * whole map to save on the website when [push] is true, and [base] what to remember for the
     * next merge.
     */
    data class Merged(val local: Map<String, String>, val remote: Map<String, String>, val push: Boolean, val base: Map<String, String>)

    /**
     * Merges this device's keys with the website's, one name at a time. [names] are the keys this
     * device has a setting for; any other on the website (another kind of device's) is kept as it
     * is. [base] holds the [fingerprint] of each key as the last sync left it, or is null when this
     * profile has never synced its keys (a new device, or one from before keys synced):
     *
     * - A key changed or cleared here since the last sync goes to the website.
     * - One left alone here takes the website's, which clears it when it was removed elsewhere.
     * - On a first sync nothing is cleared: the website's keys win where it has them, and this
     *   device's fill in the rest.
     *
     * [remoteReadable] false means the website couldn't decrypt what it holds (its encryption key
     * changed): that is not "every key was removed", so this device keeps its keys and saves
     * them again.
     */
    fun merge(
        local: Map<String, String>,
        remote: Map<String, String>,
        base: Map<String, String>?,
        names: Collection<String>,
        remoteReadable: Boolean = true,
    ): Merged {
        // A blank value is no key, on either side: it never replaces one, nor is it kept.
        val theirs = if (remoteReadable) remote.filterValues { it.isNotBlank() } else emptyMap()
        val known = if (remoteReadable) base else null
        val result = names.mapNotNull { name ->
            val mine = local[name]?.takeIf { it.isNotBlank() }
            val changedHere = if (known == null) name !in theirs else mine?.let(::fingerprint) != known[name]
            (if (changedHere) mine else theirs[name])?.let { name to it }
        }.toMap()
        val saved = theirs.filterKeys { it !in names } + result
        return Merged(
            local = result,
            remote = saved,
            push = saved != remote || !remoteReadable && saved.isNotEmpty(),
            base = result.mapValues { fingerprint(it.value) },
        )
    }

    /** SHA-256 of [key], so what was last synced can be compared without a second copy of the keys on disk. */
    fun fingerprint(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
