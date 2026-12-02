package com.fetch.tv.ui.components.rating

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.tracking.TRACKING_RATING_MAX
import com.fetch.tv.core.tracking.TRACKING_RATING_MIN
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.theme.FetchTheme

/**
 * Picks a 1 to 10 rating for a title (#652): two rows of five, so Left and Right step through the
 * scores and Down reaches "Remove rating". Focus starts on the current rating, or on the middle.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun RatingPickerDialog(
    title: String,
    currentRating: Int?,
    providerNames: String,
    isPending: Boolean,
    onRate: (Int) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val initial = currentRating?.coerceIn(TRACKING_RATING_MIN, TRACKING_RATING_MAX) ?: DEFAULT_FOCUS
    val focusRequesters = remember { List(TRACKING_RATING_MAX) { FocusRequester() } }
    LaunchedEffect(Unit) {
        runCatching { focusRequesters[initial - 1].requestFocus() }
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.rating_dialog_title, title),
        subtitle = if (currentRating != null) {
            stringResource(R.string.rating_dialog_subtitle_current, currentRating, providerNames)
        } else {
            stringResource(R.string.rating_dialog_subtitle, providerNames)
        }
    ) {
        (TRACKING_RATING_MIN..TRACKING_RATING_MAX).chunked(5).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
            ) {
                row.forEach { score ->
                    val isCurrent = score == currentRating
                    val label = stringResource(R.string.rating_score_label, score)
                    Button(
                        onClick = { onRate(score) },
                        enabled = !isPending,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequesters[score - 1])
                            .semantics {
                                contentDescription = label
                                selected = isCurrent
                            },
                        colors = ButtonDefaults.colors(
                            containerColor = if (isCurrent) FetchTheme.colors.Secondary else FetchTheme.colors.BackgroundCard,
                            contentColor = if (isCurrent) FetchTheme.colors.Background else FetchTheme.colors.TextPrimary
                        )
                    ) {
                        Text(score.toString())
                    }
                }
            }
        }
        if (currentRating != null) {
            Button(
                onClick = onClear,
                enabled = !isPending,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundCard,
                    contentColor = FetchTheme.colors.TextPrimary
                )
            ) {
                Text(stringResource(R.string.rating_remove))
            }
        }
    }
}

/** The tracker names a rating goes to, as the dialog says them: "Trakt and Simkl". */
@Composable
fun ratingProviderNames(providers: List<com.fetch.tv.core.tracking.TrackingProviderId>): String {
    val names = providers.map { id ->
        when (id) {
            com.fetch.tv.core.tracking.TrackingProviderId.TRAKT -> stringResource(R.string.rating_provider_trakt)
            com.fetch.tv.core.tracking.TrackingProviderId.SIMKL -> stringResource(R.string.rating_provider_simkl)
            else -> id.name
        }
    }
    return when (names.size) {
        0 -> ""
        1 -> names.single()
        else -> stringResource(R.string.rating_provider_both, names[0], names[1])
    }
}

private const val DEFAULT_FOCUS = 7

/** What the TV says after a rating, by how it went. */
fun ratingResultMessage(
    context: android.content.Context,
    result: com.fetch.tv.core.tracking.TitleRatingResult,
    rating: Int?
): String = when (result) {
    com.fetch.tv.core.tracking.TitleRatingResult.SAVED ->
        if (rating == null) context.getString(R.string.rating_removed) else context.getString(R.string.rating_saved, rating)
    com.fetch.tv.core.tracking.TitleRatingResult.QUEUED -> context.getString(R.string.rating_queued)
    com.fetch.tv.core.tracking.TitleRatingResult.REJECTED -> context.getString(R.string.rating_rejected)
    com.fetch.tv.core.tracking.TitleRatingResult.BLOCKED -> context.getString(R.string.rating_blocked)
    com.fetch.tv.core.tracking.TitleRatingResult.NOT_CONNECTED -> context.getString(R.string.rating_not_connected)
    com.fetch.tv.core.tracking.TitleRatingResult.NOT_RATABLE -> context.getString(R.string.rating_not_ratable)
}
