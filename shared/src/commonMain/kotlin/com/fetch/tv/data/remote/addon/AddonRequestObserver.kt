package com.fetch.tv.data.remote.addon

/** How one addon request ended, as Addons › Addon health shows it. */
enum class AddonRequestOutcome { SUCCESS, EMPTY, ERROR, TIMEOUT }

/** Which kind of request it was. */
enum class AddonRequestKind { STREAM, CATALOG, META }

/** Told the time and outcome of each request [AddonClient] makes (the desktop's AddonHealthTracker). */
fun interface AddonRequestObserver {
    fun onRequest(addonName: String, kind: AddonRequestKind, outcome: AddonRequestOutcome, latencyMs: Long, error: String?)
}
