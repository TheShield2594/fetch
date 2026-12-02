package com.fetch.tv.ui.screens.detail

import com.fetch.tv.core.util.WatchedWhen
import com.fetch.tv.core.tracking.TrackingMembershipRemovalConfirmation
import com.fetch.tv.domain.model.DetailImdbRatingsVisibility
import com.fetch.tv.domain.model.EpisodeOptionsOverlayStyle
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.MetaTrailer
import com.fetch.tv.domain.model.NextToWatch
import com.fetch.tv.domain.model.TraktCommentReview
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.model.LibraryListTab
import com.fetch.tv.domain.model.LibrarySourceMode
import com.fetch.tv.domain.model.MDBListRatings
import com.fetch.tv.domain.model.HomeImdbRatingsVisibility

enum class MoreLikeThisSource {
    TMDB,
    TRAKT,
    SIMKL,

    /** The media server's own similar titles, for a server title with no external id (#655). */
    SERVER
}

enum class CommentsMode {
    TITLE,
    EPISODE
}

data class MetaDetailsUiState(
    val isLoading: Boolean = true,
    val meta: Meta? = null,
    val error: String? = null,
    val selectedSeason: Int = 1,
    val seasons: List<Int> = emptyList(),
    val episodesForSeason: List<Video> = emptyList(),
    val isInLibrary: Boolean = false,
    val nextToWatch: NextToWatch? = null,
    val episodeProgressMap: Map<Pair<Int, Int>, WatchProgress> = emptyMap(),
    /** The active profile may not see this title's trailers (above its limit, or hidden). */
    val trailersBlocked: Boolean = false,
    val trailerUrl: String? = null,
    val trailerAudioUrl: String? = null,
    val isTrailerPlaying: Boolean = false,
    val isBackgroundTrailerPlaying: Boolean = false,
    val pauseBackgroundTrailerOnScroll: Boolean = true,
    val isTrailerLoading: Boolean = false,
    val showTrailerControls: Boolean = false,
    val hideLogoDuringTrailer: Boolean = false,
    val isSharedTrailerOverlayVisible: Boolean = false,
    val isSharedTrailerLoading: Boolean = false,
    val sharedTrailerUrl: String? = null,
    val sharedTrailerAudioUrl: String? = null,
    val sharedTrailerErrorMessage: String? = null,
    val selectedSharedTrailer: MetaTrailer? = null,
    val trailerButtonEnabled: Boolean = false,
    val librarySourceMode: LibrarySourceMode = LibrarySourceMode.LOCAL,
    val libraryListTabs: List<LibraryListTab> = emptyList(),
    val isInWatchlist: Boolean = false,
    val showListPicker: Boolean = false,
    val pickerMembership: Map<String, Boolean> = emptyMap(),
    val pickerPending: Boolean = false,
    val pickerError: String? = null,
    val defaultLibraryTogglePending: Boolean = false,
    val removalConfirmations: List<TrackingMembershipRemovalConfirmation> = emptyList(),
    val isMovieWatched: Boolean = false,
    val isMovieWatchedPending: Boolean = false,
    val watchedEpisodes: Set<Pair<Int, Int>> = emptySet(),
    val episodeWatchedPendingKeys: Set<String> = emptySet(),
    val blurUnwatchedEpisodes: Boolean = false,
    val randomEpisodeEnabled: Boolean = false,
    val episodeShuffle: com.fetch.tv.domain.model.EpisodeShuffleSettings = com.fetch.tv.domain.model.EpisodeShuffleSettings(),
    val shufflePoolEmpty: Boolean = false,
    val episodeOptionsOverlayStyle: EpisodeOptionsOverlayStyle = EpisodeOptionsOverlayStyle.BLUR,
    val overallRatingsVisibility: HomeImdbRatingsVisibility = HomeImdbRatingsVisibility.SHOW_ALL,
    val detailImdbRatingsVisibility: DetailImdbRatingsVisibility = DetailImdbRatingsVisibility.SHOW_ALL,
    val showFullReleaseDate: Boolean = true,
    val moreLikeThis: List<MetaPreview> = emptyList(),
    val moreLikeThisSource: MoreLikeThisSource? = null,
    val collection: List<MetaPreview> = emptyList(),
    val collectionName: String? = null,
    val relatedWatchedStatus: Map<String, Boolean> = emptyMap(),
    val episodeImdbRatings: Map<Pair<Int, Int>, Double> = emptyMap(),
    val isEpisodeRatingsLoading: Boolean = false,
    val episodeRatingsError: String? = null,
    val mdbListRatings: MDBListRatings? = null,
    val mdbListRatingOrder: List<String> = com.fetch.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER,
    val isMdbListRatingsActive: Boolean = false,
    val tmdbRating: Float? = null,
    val comments: List<TraktCommentReview> = emptyList(),
    val commentsCurrentPage: Int = 0,
    val commentsPageCount: Int = 0,
    val isCommentsLoading: Boolean = false,
    val isCommentsLoadingMore: Boolean = false,
    val commentsError: String? = null,
    val shouldShowCommentsSection: Boolean = false,
    val commentsMode: CommentsMode = CommentsMode.TITLE,
    val commentsEpisodeTarget: Video? = null,
    val selectedComment: TraktCommentReview? = null,
    val userMessage: String? = null,
    val userMessageIsError: Boolean = false,
    /** A connected tracker takes ratings and the title has an id to rate it by (#652). */
    val canRate: Boolean = false,
    val ratingProviders: List<com.fetch.tv.core.tracking.TrackingProviderId> = emptyList(),
    /** The profile's rating of the title, 1 to 10, when a tracker reports one. */
    val userRating: Int? = null,
    val isRatingPending: Boolean = false
)

sealed class MetaDetailsEvent {
    data class OnSeasonSelected(val season: Int) : MetaDetailsEvent()
    data class OnCommentsModeSelected(val mode: CommentsMode) : MetaDetailsEvent()
    data class OnCommentsEpisodeSelected(val video: Video) : MetaDetailsEvent()
    data object OnToggleLibrary : MetaDetailsEvent()
    data object OnRetry : MetaDetailsEvent()
    data object OnRetryComments : MetaDetailsEvent()
    data object OnLoadMoreComments : MetaDetailsEvent()
    data class OnCommentSelected(val review: TraktCommentReview) : MetaDetailsEvent()
    data class OnAdvanceCommentOverlay(val direction: Int) : MetaDetailsEvent()
    data object OnDismissCommentOverlay : MetaDetailsEvent()
    data object OnUserInteraction : MetaDetailsEvent()
    data object OnPlayButtonFocused : MetaDetailsEvent()
    data object OnTrailerButtonClick : MetaDetailsEvent()
    data object OnTrailerEnded : MetaDetailsEvent()
    /** The hero / Trailer-button trailer stopped on a playback error. */
    data object OnTrailerPlaybackFailed : MetaDetailsEvent()
    data class OnSharedTrailerSelected(val trailer: MetaTrailer) : MetaDetailsEvent()
    data object OnDismissSharedTrailer : MetaDetailsEvent()
    data object OnRetrySharedTrailer : MetaDetailsEvent()
    /** The trailers-row overlay's trailer stopped on a playback error. */
    data object OnSharedTrailerPlaybackFailed : MetaDetailsEvent()
    data object OnToggleMovieWatched : MetaDetailsEvent()
    data class OnToggleEpisodeWatched(val video: Video) : MetaDetailsEvent()
    data class OnMarkSeasonWatched(val season: Int) : MetaDetailsEvent()
    data class OnMarkSeasonUnwatched(val season: Int) : MetaDetailsEvent()
    data class OnMarkPreviousEpisodesWatched(val video: Video) : MetaDetailsEvent()
    data class OnMarkPreviousSeasonsWatched(val season: Int) : MetaDetailsEvent()
    /** "Mark watched on…": [target] logged at [whenWatched] rather than now. */
    data class OnMarkWatchedOn(val target: WatchedOnTarget, val whenWatched: WatchedWhen) : MetaDetailsEvent()
    data object OnLibraryLongPress : MetaDetailsEvent()
    data class OnPickerMembershipToggled(val listKey: String) : MetaDetailsEvent()
    data object OnPickerSave : MetaDetailsEvent()
    data object OnPickerDismiss : MetaDetailsEvent()
    data object OnRemovalConfirmed : MetaDetailsEvent()
    data object OnRemovalCancelled : MetaDetailsEvent()
    data object OnClearMessage : MetaDetailsEvent()
    /** Rates the title 1 to 10 on the connected trackers, or removes the rating when null (#652). */
    data class OnRate(val rating: Int?) : MetaDetailsEvent()
    data object OnLifecyclePause : MetaDetailsEvent()
}

/**
 * Leaves "Not interested" titles (#650) out of More like this. The collection rail lists a
 * franchise in order, so it keeps them.
 */
internal fun MetaDetailsUiState.withoutNotInterested(
    visibility: com.fetch.tv.core.hidden.TitleVisibility
): MetaDetailsUiState {
    val similar = visibility.filterSuggestions(moreLikeThis)
    return if (similar === moreLikeThis) this else copy(moreLikeThis = similar)
}

/** Leaves out More like this and collection titles the active profile may not see. */
internal fun MetaDetailsUiState.filteredForProfile(
    parentalControls: com.fetch.tv.core.parental.ParentalControls
): MetaDetailsUiState {
    if (!parentalControls.filtersContent()) return this
    val similar = parentalControls.filterPreviews(moreLikeThis)
    val inCollection = parentalControls.filterPreviews(collection)
    if (similar === moreLikeThis && inCollection === collection) return this
    return copy(moreLikeThis = similar, collection = inCollection)
}
