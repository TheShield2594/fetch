package com.fetch.tv.kit

/**
 * Where watch history can be imported from or into, as Settings › Import shows it. [id] is one
 * of [ImportPlaces]; [name] is the service's name ("Trakt"), or "this Apple TV".
 */
class ImportPlace(val id: String, val name: String)

/**
 * What the open profile can import now, as the Android TV's "Import from another source" offers
 * it: [target] is its source of truth (the watch progress source it uses, else this Apple TV),
 * [sources] every other place it has (the website while paired, each tracker while connected,
 * and this Apple TV).
 */
class ImportChoices(val target: ImportPlace, val sources: List<ImportPlace>)

/**
 * How an import went, as the Android TV reports it: watched marks and resume points imported,
 * skipped (already there, or older than what the target has), and not accepted by the target.
 * [profileChanged]: another profile opened partway, so the rest wasn't written.
 */
/** A Stremio link code: approve [code] at [link] (the QR opens it) for [FetchKit.importFromStremio]. */
class StremioCodeSummary(val code: String, val link: String)

class ImportSummary(
    val source: ImportPlace,
    val target: ImportPlace,
    val watchedImported: Int,
    val watchedSkipped: Int,
    val progressImported: Int,
    val progressSkipped: Int,
    val failed: Int,
    val profileChanged: Boolean,
    /** Series whose watched episodes the source has but couldn't be placed (Stremio's, without an episode list). */
    val unreadable: Int = 0,
    /**
     * A Stremio import whose sign-out Stremio didn't confirm afterwards (refused, or not reached):
     * the import itself finished; its session may still be open on Stremio's side.
     */
    val signOutUnconfirmed: Boolean = false
) {
    internal fun withSignOutUnconfirmed() = ImportSummary(
        source, target, watchedImported, watchedSkipped, progressImported, progressSkipped, failed, profileChanged, unreadable,
        signOutUnconfirmed = true
    )
}

object ImportPlaces {
    const val FETCH = LibrarySources.FETCH
    const val TRAKT = LibrarySources.TRAKT
    const val SIMKL = LibrarySources.SIMKL
    const val MDBLIST = LibrarySources.MDBLIST

    /** A Stremio account, read once through a link code (`FetchKit.importFromStremio`); never a target. */
    const val STREMIO = "stremio"
    const val STREMIO_NAME = "Stremio"

    /** The profile's progress on this Apple TV. */
    const val DEVICE = "device"

    /** The name the Library and the import give this Apple TV. */
    const val DEVICE_NAME = "This Apple TV"
}
