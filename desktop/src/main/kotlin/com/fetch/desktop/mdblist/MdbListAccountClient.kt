package com.fetch.desktop.mdblist

import com.fetch.tv.data.mdblist.MdbListAccount
import kotlinx.serialization.Serializable
import java.util.Properties

/**
 * This build's MDBList OAuth client id, as the TV's `MDBLIST_CLIENT_ID`: `mdblistClientId` in
 * `/fetch-desktop.properties`, else the `MDBLIST_CLIENT_ID` environment variable. Blank means the
 * device sign-in is unavailable; an account can still be connected with an API key.
 */
object MdbListCredentials {
    fun clientId(): String = from(
        Properties().apply {
            runCatching { MdbListCredentials::class.java.getResourceAsStream("/fetch-desktop.properties")?.use(::load) }
        },
        System::getenv
    )

    internal fun from(props: Properties, env: (String) -> String?): String =
        props.getProperty("mdblistClientId").usable() ?: env("MDBLIST_CLIENT_ID").usable() ?: ""

    private fun String?.usable(): String? = this?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("$") }
}

/** `mdblist.json` in the profile folder: the account and the lists hidden from the Library. */
@Serializable
data class MdbListAccountFile(
    val account: MdbListAccount? = null,
    /** Keys of lists left out of the Library and Manage lists (TV: MDBList › Library lists). */
    val hiddenLists: Set<String> = emptySet()
)

