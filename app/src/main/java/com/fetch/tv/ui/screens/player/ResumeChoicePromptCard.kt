package com.fetch.tv.ui.screens.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.theme.FetchTheme

/**
 * "Resume from 42:10 (this TV) or 51:30 (Trakt)?" (#937). Playback has already opened at the synced
 * position, the one marked current; like the "Prefer next time" prompt it never takes focus on its
 * own, so OK keeps pausing and a deliberate Up reaches it.
 */
@Composable
internal fun ResumeChoicePromptCard(
    prompt: ResumeChoicePrompt,
    focusRequester: FocusRequester,
    hasFocus: Boolean,
    onChoose: (useThisDevice: Boolean) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val otherLabel = stringResource(prompt.otherOrigin.labelRes)
    Column(
        modifier = modifier
            .background(FetchTheme.colors.Player.ScrimStrong, RoundedCornerShape(FetchTheme.radii.md))
            .padding(FetchTheme.spacing.lg)
            .focusGroup()
            .onFocusChanged { onFocusChanged(it.hasFocus) },
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
    ) {
        Text(
            text = stringResource(R.string.resume_choice_title),
            style = FetchTheme.textStyles.titleStrong,
            color = FetchTheme.colors.Player.TextPrimary
        )
        if (!hasFocus) {
            Text(
                text = stringResource(R.string.prefer_next_time_hint),
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.Player.TextSecondary
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
            PlayerOverlayButton(
                text = stringResource(R.string.resume_choice_this_device, formatTime(prompt.devicePositionMs)),
                onClick = { onChoose(true) },
                primary = true,
                modifier = Modifier.focusRequester(focusRequester)
            )
            PlayerOverlayButton(
                text = stringResource(R.string.resume_choice_other, formatTime(prompt.otherPositionMs), otherLabel),
                onClick = { onChoose(false) },
                primary = false
            )
        }
    }
}
