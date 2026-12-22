package com.fetch.tv.ui.screens.home

import android.text.format.DateFormat
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveSportsProgram
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import com.fetch.tv.ui.screens.player.DialogButton
import com.fetch.tv.ui.theme.FetchTheme
import java.util.Date

/** A game coming up, opened from Home (#1679): a reminder for its start, or its channel as it is now. */
@Composable
internal fun LiveGameDialog(
    game: LiveSportsProgram,
    reminderSet: Boolean,
    onToggleReminder: () -> Unit,
    onWatch: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val format = remember(context) { DateFormat.getTimeFormat(context) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocusAfterFrames() }
    FetchDialog(
        onDismiss = onDismiss,
        title = game.program.title,
        subtitle = "${game.channel.name} · " + stringResource(
            R.string.live_tv_program_time,
            format.format(Date(game.program.startMs)),
            format.format(Date(game.program.endMs))
        )
    ) {
        Text(
            text = stringResource(R.string.live_tv_later_hint),
            style = MaterialTheme.typography.bodySmall,
            color = FetchTheme.colors.TextTertiary
        )
        DialogButton(
            text = stringResource(if (reminderSet) R.string.live_tv_reminder_remove else R.string.live_tv_remind_me),
            onClick = onToggleReminder,
            isPrimary = true,
            modifier = Modifier.fillMaxWidth().focusRequester(focus)
        )
        DialogButton(
            text = stringResource(R.string.live_tv_watch_channel, game.channel.name),
            onClick = onWatch,
            isPrimary = false,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
