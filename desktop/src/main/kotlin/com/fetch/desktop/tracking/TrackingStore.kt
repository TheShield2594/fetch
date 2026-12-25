package com.fetch.desktop.tracking

import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.desktop.data.AppDirs
import com.fetch.desktop.data.PrivateFiles
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One signed-in tracking account. */
@Serializable
data class TrackingAccount(
    val tokens: TrackingTokens,
    val userName: String? = null,
    /** Made for one sign-in, to tell accounts apart when the service didn't say whose it is. */
    val signInId: String? = null
) {
    /** Whose account this is, as far as is known: its name, else the sign-in. */
    val identity: String? get() = userName?.takeIf { it.isNotBlank() } ?: signInId
}

/** The signed-in Trakt and Simkl accounts; null means signed out. */
@Serializable
data class TrackingAccounts(val trakt: TrackingAccount? = null, val simkl: TrackingAccount? = null)

/** The signed-in AniList and MyAnimeList accounts; null means signed out. */
@Serializable
data class AnimeAccounts(val aniList: TrackingAccount? = null, val mal: TrackingAccount? = null)

/**
 * Keeps signed-in accounts in [file]. It holds OAuth tokens, so it is written atomically and
 * made readable by its owner only (where the file system supports POSIX permissions).
 */
open class AccountsStore<T>(private val file: File, private val serializer: KSerializer<T>, private val signedOut: () -> T) {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; prettyPrint = true }

    /** The saved accounts, or none when the file is missing or unreadable. */
    fun load(): T {
        if (!file.exists()) return signedOut()
        return try {
            json.decodeFromString(serializer, file.readText())
        } catch (_: Exception) {
            signedOut()
        }
    }

    fun save(accounts: T) {
        // Owner-only (600), written then renamed so a crash never leaves half a file.
        PrivateFiles.writeText(file, json.encodeToString(serializer, accounts))
    }
}

/** Trakt's and Simkl's sign-ins, in `tracking.json`. */
class TrackingStore(file: File = File(AppDirs.config, "tracking.json")) :
    AccountsStore<TrackingAccounts>(file, TrackingAccounts.serializer(), ::TrackingAccounts)

/** AniList's and MyAnimeList's sign-ins, in `anime-tracking.json`. */
class AnimeTrackingStore(file: File) : AccountsStore<AnimeAccounts>(file, AnimeAccounts.serializer(), ::AnimeAccounts)
