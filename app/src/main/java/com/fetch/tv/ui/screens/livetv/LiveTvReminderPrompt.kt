package com.fetch.tv.ui.screens.livetv

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvReminder
import com.fetch.tv.core.livetv.LiveTvReminders
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.navigation.Screen
import com.fetch.tv.ui.screens.detail.DetailButton
import kotlinx.coroutines.launch
import java.util.Date

/**
 * "Bears at Packers has started", over whatever is on screen, when a programme with a reminder
 * starts while the app is open (#1680). Watch now tunes to its channel; Back or Dismiss drops it.
 */
@Composable
fun LiveTvReminderPrompt(reminders: LiveTvReminders, navController: NavHostController) {
    val due by remember(reminders) { reminders.due }.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    // Gone as soon as it is answered, not once the store has caught up.
    var answered by remember { mutableStateOf<String?>(null) }
    val reminder = due?.takeIf { it.key != answered } ?: return
    ReminderDialog(
        reminder = reminder,
        onWatch = {
            answered = reminder.key
            scope.launch { reminders.done(reminder) }
            reminders.onWatch(reminder)
            navController.navigate(Screen.Stream.liveChannelRoute(reminder.channel)) {
                // What was playing ends here: a player left underneath would hold its stream open.
                popUpTo(Screen.Player.route) { inclusive = true }
            }
        },
        onDismiss = {
            answered = reminder.key
            scope.launch { reminders.done(reminder) }
        }
    )
}

@Composable
private fun ReminderDialog(reminder: LiveTvReminder, onWatch: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val format = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.live_tv_reminder_started, reminder.title),
        subtitle = "${reminder.channelName} · " + stringResource(
            R.string.live_tv_program_time,
            format.format(Date(reminder.startMs)),
            format.format(Date(reminder.endMs))
        )
    ) {
        DetailButton(onClick = onWatch, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.live_tv_reminder_watch))
        }
        DetailButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.live_tv_reminder_dismiss))
        }
    }
}
