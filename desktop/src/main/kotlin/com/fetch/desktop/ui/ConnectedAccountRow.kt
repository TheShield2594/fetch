package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fetch.desktop.i18n.tr
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** The lines a [ConnectedAccountRow] shows under its title (pure, for tests). */
internal object AccountLines {
    /** "Connected as Ann", or "Connected" with no name: the TV's `*_connected_as`. */
    fun who(name: String?): String = name?.takeIf { it.isNotBlank() }?.let { tr("Connected as %1\$s", it) } ?: tr("Connected")

    /**
     * When it last synced: "Syncing…" while it does, the failure when the last one failed,
     * "Last synced 14:02" (with the date when it wasn't today), or that Fetch syncs at start-up.
     * Null for an account with nothing to sync.
     */
    fun lastSync(syncs: Boolean, syncing: Boolean, error: String?, at: Long?, now: Long = System.currentTimeMillis()): String? = when {
        !syncs -> null
        syncing -> tr("Syncing…")
        error != null -> tr("The last sync failed: %1\$s", error)
        at != null -> tr("Last synced %1\$s", syncTime(at, now))
        else -> tr("Fetch syncs when it starts.")
    }

    private fun syncTime(at: Long, now: Long): String {
        val day = { ms: Long -> Calendar.getInstance().apply { timeInMillis = ms }.let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) } }
        val format = if (day(at) == day(now)) DateFormat.getTimeInstance(DateFormat.SHORT) else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        return format.format(Date(at))
    }
}

/**
 * A connected account, the same on every page (#900): who it is, when it last synced, Sync now
 * and Disconnect, in that order. Disconnect asks first. [onSyncNow] null is an account with
 * nothing to sync (YouTube), which then shows neither the time nor the button. [detail] is a
 * line about what the account does; [actions] go before Sync now (YouTube's Switch channel).
 */
@Composable
internal fun ConnectedAccountRow(
    title: String,
    who: String?,
    onDisconnect: () -> Unit,
    name: String = title,
    lastSyncedAt: Long? = null,
    syncing: Boolean = false,
    syncError: String? = null,
    onSyncNow: (() -> Unit)? = null,
    detail: String? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val confirm = rememberConfirm()
    val lines = listOfNotNull(
        AccountLines.who(who),
        AccountLines.lastSync(onSyncNow != null, syncing, syncError, lastSyncedAt),
        detail?.let(::tr)
    )
    SettingsRow(title, lines.joinToString("\n"), descriptionIsError = syncError != null && !syncing) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            actions()
            if (onSyncNow != null) {
                if (syncing) CircularProgressIndicator(Modifier.size(20.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
                SecondaryButton("Sync now", enabled = !syncing, onClick = onSyncNow)
            }
            SecondaryButton("Disconnect", onClick = { confirm.askDisconnect(name, onDisconnect) })
        }
    }
}
