package com.fetch.tv.updater

/**
 * The "What's new" card shown the first time Fetch opens on a new version: up to three plain
 * lines written for that version in res/values/whats_new.xml (see docs/releasing.md).
 */
internal object WhatsNewPolicy {
    const val MAX_LINES = 3

    /**
     * Whether the card is due for [installedVersion]. Only after an update, never on a fresh
     * install, and only when the lines were written for this exact version, so a release that
     * didn't write any can't repeat the last one's.
     */
    fun isDue(
        installedVersion: String,
        linesVersion: String,
        seenVersion: String?,
        isUpgrade: Boolean,
        hasLines: Boolean
    ): Boolean {
        if (!isUpgrade || !hasLines) return false
        val installed = VersionUtils.normalize(installedVersion)
        if (linesVersion.isBlank() || VersionUtils.normalize(linesVersion) != installed) return false
        return seenVersion == null || VersionUtils.normalize(seenVersion) != installed
    }

    /** The lines to show: blank ones dropped, at most [MAX_LINES]. */
    fun lines(raw: List<String>): List<String> =
        raw.map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_LINES)
}
