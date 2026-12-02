package com.fetch.tv.ui.components.posteroptions

import com.fetch.tv.ui.theme.FetchTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Divider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.tracking.TrackingMembershipRemovalImpact
import com.fetch.tv.core.tracking.TrackingMembershipRemovalConfirmation
import com.fetch.tv.core.tracking.LOCAL_LIBRARY_LIST_KEY
import com.fetch.tv.core.tracking.supportsMembershipFor
import com.fetch.tv.domain.model.LibraryListTab
import com.fetch.tv.domain.model.localizedMembershipTitle
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.screens.profile.ParentalTitleDialogHost
import com.fetch.tv.ui.screens.profile.ParentalTitleMenuButton
import com.fetch.tv.ui.screens.profile.parentalTitleOf
import com.fetch.tv.ui.theme.FetchStatusTones

/**
 * The parental title dialog the poster menu opens. The default makes its own Hilt view model;
 * a screen test with no Hilt component provides an empty host instead.
 */
internal val LocalParentalTitleDialogHost = androidx.compose.runtime.staticCompositionLocalOf<@Composable () -> Unit> {
    { com.fetch.tv.ui.screens.profile.ParentalTitleDialogHost() }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PosterOptionsDialog(
    title: String,
    isInLibrary: Boolean,
    isLibraryPending: Boolean,
    showManageLists: Boolean,
    isMovie: Boolean,
    isSeries: Boolean = false,
    isWatched: Boolean,
    isWatchedPending: Boolean,
    onDismiss: () -> Unit,
    onDetails: () -> Unit,
    onToggleLibrary: () -> Unit,
    onToggleWatched: () -> Unit,
    /** "Not interested" (#650); null where the menu isn't on a suggestion (library, lists). */
    onNotInterested: (() -> Unit)? = null,
    /** Further entries after the built-in ones, such as the parental one. */
    extraActions: @Composable () -> Unit = {},
    /** Puts Add to / Remove from library first and focused, for screens that browse new titles (#857). */
    libraryActionFirst: Boolean = false,
    /** "Rate" (#652); null when no tracker that takes ratings is connected. */
    onRate: (() -> Unit)? = null,
    currentRating: Int? = null
) {
    val primaryFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        primaryFocusRequester.requestFocus()
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = stringResource(R.string.home_poster_dialog_subtitle),
        scrollable = true
    ) {
        val detailsButton: @Composable () -> Unit = {
            Button(
                onClick = onDetails,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (libraryActionFirst) Modifier else Modifier.focusRequester(primaryFocusRequester)),
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundCard,
                    contentColor = FetchTheme.colors.TextPrimary
                )
            ) {
                Text(stringResource(R.string.cw_action_go_to_details))
            }
        }
        val libraryButton: @Composable () -> Unit = {
            Button(
                onClick = onToggleLibrary,
                enabled = !isLibraryPending,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (libraryActionFirst) Modifier.focusRequester(primaryFocusRequester) else Modifier),
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundCard,
                    contentColor = FetchTheme.colors.TextPrimary
                )
            ) {
                Text(
                    if (showManageLists) {
                        stringResource(R.string.library_manage_lists)
                    } else {
                        if (isInLibrary) {
                            stringResource(R.string.hero_remove_from_library)
                        } else {
                            stringResource(R.string.hero_add_to_library)
                        }
                    }
                )
            }
        }
        if (libraryActionFirst) {
            libraryButton()
            detailsButton()
        } else {
            detailsButton()
            libraryButton()
        }

        if (isMovie || isSeries) {
            Button(
                onClick = onToggleWatched,
                enabled = !isWatchedPending,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundCard,
                    contentColor = FetchTheme.colors.TextPrimary
                )
            ) {
                Text(
                    if (isWatched) {
                        stringResource(R.string.hero_mark_unwatched)
                    } else {
                        stringResource(R.string.hero_mark_watched)
                    }
                )
            }
        }

        if (onRate != null) {
            Button(
                onClick = onRate,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundCard,
                    contentColor = FetchTheme.colors.TextPrimary
                )
            ) {
                Text(
                    if (currentRating != null) {
                        stringResource(R.string.rating_action_rated, currentRating)
                    } else {
                        stringResource(R.string.rating_action_rate)
                    }
                )
            }
        }

        if (onNotInterested != null) {
            Button(
                onClick = onNotInterested,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundCard,
                    contentColor = FetchTheme.colors.TextPrimary
                )
            ) {
                Text(stringResource(R.string.poster_options_not_interested))
            }
        }

        extraActions()
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PosterListPickerDialog(
    title: String,
    tabs: List<LibraryListTab>,
    membership: Map<String, Boolean>,
    isPending: Boolean,
    error: String?,
    onToggle: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    val primaryFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        primaryFocusRequester.requestFocus()
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = stringResource(R.string.detail_lists_subtitle),
        width = 500.dp,
        scrollable = true
    ) {
        if (!error.isNullOrBlank()) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = FetchStatusTones.errorText
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(tabs, key = { it.key }) { tab ->
                val selected = membership[tab.key] == true
                val titleText = if (selected) "✓ ${tab.localizedMembershipTitle()}" else tab.localizedMembershipTitle()
                Button(
                    onClick = { onToggle(tab.key) },
                    enabled = !isPending,
                    modifier = if (tab.key == tabs.firstOrNull()?.key) {
                        Modifier
                            .fillMaxWidth()
                            .focusRequester(primaryFocusRequester)
                    } else {
                        Modifier.fillMaxWidth()
                    },
                    colors = ButtonDefaults.colors(
                        containerColor = if (selected) FetchTheme.colors.FocusBackground else FetchTheme.colors.BackgroundCard,
                        contentColor = FetchTheme.colors.TextPrimary
                    )
                ) {
                    Text(
                        text = titleText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Divider(color = FetchTheme.colors.Border, thickness = FetchTheme.spacing.hairline)

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Button(
                onClick = onSave,
                enabled = !isPending,
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundCard,
                    contentColor = FetchTheme.colors.TextPrimary
                )
            ) {
                Text(if (isPending) stringResource(R.string.action_saving) else stringResource(R.string.action_save))
            }
        }
    }
}

@Composable
fun PosterOptionsHost(
    state: PosterOptionsState,
    controller: PosterOptionsController,
    onNavigateToDetail: (id: String, type: String, addonBaseUrl: String) -> Unit,
    /**
     * Offers "Not interested" (#650). On for menus over suggestions (Home rows, See all, Search,
     * More like this); off over the library and the profile's own lists, which it doesn't filter.
     */
    showNotInterested: Boolean = false,
    /** Screen-specific entries (e.g. Home's pin row), shown before the parental one. */
    extraActions: @Composable (target: com.fetch.tv.domain.model.MetaPreview) -> Unit = {},
    /** See [PosterOptionsDialog]: the library entry first and focused (#857). */
    libraryActionFirst: Boolean = false
) {
    // A write that fails after the menu has closed would otherwise go unnoticed.
    val context = androidx.compose.ui.platform.LocalContext.current
    val actionError = state.actionError
    LaunchedEffect(actionError) {
        if (actionError != null) {
            android.widget.Toast.makeText(context, actionError, android.widget.Toast.LENGTH_LONG).show()
            controller.consumeActionError()
        }
    }
    // Every menu action closes the menu, so say that it worked.
    val actionConfirmation = state.actionConfirmation
    LaunchedEffect(actionConfirmation) {
        if (actionConfirmation != null) {
            android.widget.Toast.makeText(context, actionConfirmation, android.widget.Toast.LENGTH_SHORT).show()
            controller.consumeActionConfirmation()
        }
    }

    val target = state.target
    if (target != null) {
        val isMovie = target.apiType.equals("movie", ignoreCase = true)
        val isSeries = target.apiType.equals("series", ignoreCase = true) ||
            target.apiType.equals("tv", ignoreCase = true) ||
            target.apiType.equals("anime", ignoreCase = true)
        PosterOptionsDialog(
            title = target.name,
            isInLibrary = state.isInLibrary,
            isLibraryPending = state.isLibraryPending,
            showManageLists = state.usesListPicker,
            isMovie = isMovie,
            isSeries = isSeries,
            isWatched = state.isWatched,
            isWatchedPending = state.isWatchedPending,
            onDismiss = { controller.dismiss() },
            onDetails = {
                onNavigateToDetail(target.id, target.apiType, state.addonBaseUrl)
                controller.dismiss()
            },
            onToggleLibrary = {
                if (state.usesListPicker) {
                    controller.openListPicker()
                } else {
                    controller.toggleLibrary()
                    controller.dismiss()
                }
            },
            onToggleWatched = {
                if (isMovie) {
                    controller.toggleMovieWatched()
                } else {
                    controller.toggleSeriesWatched()
                }
                controller.dismiss()
            },
            onNotInterested = if (showNotInterested) controller::markNotInterested else null,
            libraryActionFirst = libraryActionFirst,
            onRate = if (state.canRate) controller::openRatingPicker else null,
            currentRating = state.currentRating,
            extraActions = {
                extraActions(target)
                ParentalTitleMenuButton(
                    title = parentalTitleOf(target, state.originalItemId),
                    onDone = controller::dismiss
                )
            }
        )
    }
    LocalParentalTitleDialogHost.current()

    if (state.ratingPickerActive && target != null) {
        com.fetch.tv.ui.components.rating.RatingPickerDialog(
            title = target.name,
            currentRating = state.currentRating,
            providerNames = com.fetch.tv.ui.components.rating.ratingProviderNames(state.ratingProviders),
            isPending = state.isRatingPending,
            onRate = { controller.rate(it) },
            onClear = { controller.rate(null) },
            onDismiss = controller::dismissRatingPicker
        )
    }

    if (state.listPickerActive) {
        val localTab = LibraryListTab(
            key = LOCAL_LIBRARY_LIST_KEY,
            title = stringResource(R.string.trakt_library_source_fetch),
            type = LibraryListTab.Type.WATCHLIST
        )
        val contentType = state.listPickerContentType.orEmpty()
        val destinationTabs = state.libraryListTabs.filter { tab ->
            tab.supportsMembershipFor(contentType)
        }
        PosterListPickerDialog(
            title = state.listPickerTitle.orEmpty(),
            tabs = listOf(localTab) + destinationTabs,
            membership = state.listPickerMembership,
            isPending = state.listPickerPending,
            error = state.listPickerError,
            onToggle = { key -> controller.toggleListMembership(key) },
            onSave = { controller.saveListPicker() },
            onDismiss = { controller.dismissListPicker() }
        )
    }

    val confirmations = state.removalConfirmations
    if (confirmations.isNotEmpty()) {
        TrackingRemovalConfirmationDialog(
            itemTitle = state.listPickerTitle.orEmpty(),
            confirmations = confirmations,
            isPending = state.listPickerPending,
            onConfirm = controller::confirmDestructiveRemoval,
            onDismiss = controller::cancelDestructiveRemoval
        )
    }
}

@Composable
fun TrackingRemovalConfirmationDialog(
    itemTitle: String,
    confirmations: List<TrackingMembershipRemovalConfirmation>,
    isPending: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val providers = confirmations.joinToString { confirmation ->
        confirmation.providerId.storageId.replaceFirstChar(Char::uppercase)
    }
    val impacts = confirmations.flatMapTo(linkedSetOf()) { confirmation -> confirmation.impacts }
    val impact = when (impacts) {
        setOf(TrackingMembershipRemovalImpact.WATCHED_HISTORY) ->
            stringResource(R.string.tracking_removal_impact_history)
        setOf(TrackingMembershipRemovalImpact.RATING) ->
            stringResource(R.string.tracking_removal_impact_rating)
        else -> stringResource(R.string.tracking_removal_impact_history_rating)
    }
    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.tracking_removal_title, providers),
        subtitle = stringResource(R.string.tracking_removal_message, itemTitle, providers, impact),
        width = 560.dp,
        suppressFirstKeyUp = false
    ) {
        Button(
            onClick = onConfirm,
            enabled = !isPending,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.action_remove_anyway))
        }
        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.colors(
                containerColor = FetchTheme.colors.BackgroundCard,
                contentColor = FetchTheme.colors.TextPrimary
            )
        ) {
            Text(stringResource(R.string.action_cancel))
        }
    }
}
