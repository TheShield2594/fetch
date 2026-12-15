package com.fetch.tv.core.tracking

enum class TrackingScrobbleAction(val wireValue: String) {
    START("start"),
    PAUSE("pause"),
    STOP("stop")
}

enum class TrackingSeekScrobblePolicy {
    NONE,
    STOP_AND_RESTART
}

enum class TrackingListStatus(val wireValue: String) {
    WATCHING("watching"),
    PLAN_TO_WATCH("plantowatch"),
    ON_HOLD("hold"),
    COMPLETED("completed"),
    DROPPED("dropped");

    companion object {
        fun fromWireValue(value: String?): TrackingListStatus? =
            entries.firstOrNull { status -> status.wireValue.equals(value, ignoreCase = true) }
    }
}

data class TrackingHistoryItem(
    val media: TrackingMediaReference,
    val watchedAtEpochMs: Long? = null,
    /**
     * The viewer doesn't know when they watched it. [watchedAtEpochMs] is then only an ordering
     * time; the Fetch website records the flag, other providers have no way to say it and get the
     * time as given.
     */
    val dateUnknown: Boolean = false,
    /**
     * Sent again because the first attempt's outcome is unknown (the scrobble outbox). The Fetch
     * website then answers a play of the title it already has within minutes instead of counting
     * a second one; other providers ignore it.
     */
    val isReplay: Boolean = false,
    /**
     * This write's own key, sent on every attempt of it (#1532). A manual mark kept in the
     * scrobble outbox after a failure is sent again without [isReplay], so the website answers
     * the row it already took under this key instead of counting a second play; a new mark gets
     * a new one, so a deliberate rewatch still counts. Other providers ignore it. Null on
     * finishes, which keep [isReplay].
     */
    val clientWriteId: String? = null
) {
    /**
     * Whether this mark describes a whole series rather than something that was watched.
     *
     * A mark without episode coordinates turns into a show-level entry, and providers such as Simkl
     * and MDBList answer it by marking every episode of the show watched, including episodes the user
     * never opened, which is how a single ill-timed mark wiped a full series. Only films are allowed
     * through without coordinates. An anime mark is dropped too: without more metadata the app cannot
     * tell an anime film from an anime series.
     */
    val isWholeSeriesMark: Boolean
        get() = media.episode == null && media.kind != TrackingMediaKind.MOVIE
}

data class TrackingScrobbleEvent(
    val media: TrackingMediaReference,
    val progressPercent: Double,
    /**
     * The TV profile whose playback (or import) this is. Scrobblers act for it, not for whichever
     * profile is active when they run, so a profile switch can't send it to another account. Null
     * only for callers that have no profile, which fall back to the active one.
     */
    val profileId: Int? = null
)

data class TrackingMutationResult(
    val attemptedCount: Int,
    val notFoundCount: Int = 0,
    val resolutions: List<TrackingMutationResolution> = emptyList()
) {
    val isComplete: Boolean
        get() = notFoundCount == 0
}

data class TrackingMutationResolution(
    val listStatus: TrackingListStatus? = null,
    val mediaKind: TrackingMediaKind? = null,
    val providerSubtype: String? = null
)

interface TrackingHistoryWriter {
    val providerId: TrackingProviderId

    /**
     * True when [addToHistory] sends as the given profile whichever profile is active. False (most
     * writers) when it skips, without an error, a profile that isn't the active one.
     */
    val actsForAnyProfile: Boolean
        get() = false

    suspend fun addToHistory(
        profileId: Int,
        items: Collection<TrackingHistoryItem>
    ): TrackingMutationResult

    suspend fun removeFromHistory(
        profileId: Int,
        items: Collection<TrackingMediaReference>
    ): TrackingMutationResult

    /**
     * A mark ([removal] false) or unmark of [media] for [profileId] failed and waits in the
     * [ScrobbleOutbox]: a writer whose provider this TV shows (the Fetch website) keeps it on
     * screen meanwhile, so a read of the provider doesn't bring the old state back (#1523).
     * Called again on each retry while it waits. [atMs] is when it was watched or unmarked.
     */
    fun holdWhileQueued(profileId: Int, media: TrackingMediaReference, removal: Boolean, atMs: Long) = Unit
}

interface TrackingScrobbler {
    val providerId: TrackingProviderId
    val seekScrobblePolicy: TrackingSeekScrobblePolicy
        get() = TrackingSeekScrobblePolicy.NONE

    suspend fun scrobble(action: TrackingScrobbleAction, event: TrackingScrobbleEvent)
}
