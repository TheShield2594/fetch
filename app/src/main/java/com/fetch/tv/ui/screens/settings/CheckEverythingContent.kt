package com.fetch.tv.ui.screens.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetch.tv.BuildConfig
import com.fetch.tv.R
import com.fetch.tv.core.help.HelpState
import com.fetch.tv.data.website.WebsiteHelpReport
import com.fetch.tv.data.website.WebsiteHelpReportRow
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.updater.UpdateUiState
import com.fetch.tv.updater.UpdateViewModel

/**
 * Settings → Check everything: sources, website sync, storage, updates and the TV's clock, each a
 * green or amber row with one plain sentence. Selecting an amber row does the one thing that
 * fixes it; selecting a green one checks it again.
 */
@Composable
internal fun CheckEverythingContent(
    onNavigateToAddons: () -> Unit,
    /** Null on a profile without the Account page: the row says to switch to the main profile. */
    onOpenAccount: (() -> Unit)?,
    initialFocusRequester: FocusRequester? = null
) {
    val context = LocalContext.current
    val viewModel: CheckEverythingViewModel = hiltViewModel()
    val updateViewModel: UpdateViewModel = hiltViewModel(context as ComponentActivity)
    val sources by viewModel.sources.collectAsStateWithLifecycle()
    val sync by viewModel.sync.collectAsStateWithLifecycle()
    val storage by viewModel.storage.collectAsStateWithLifecycle()
    val clock by viewModel.clock.collectAsStateWithLifecycle()
    val update by updateViewModel.uiState.collectAsStateWithLifecycle()

    // Opening the page is the moment to ask; a found update also shows its banner, the next step.
    // Not over a download already running: the check would end it as far as the page knows.
    LaunchedEffect(Unit) {
        if (!updateViewModel.uiState.value.isDownloading) {
            updateViewModel.checkForUpdates(force = true, showNoUpdateFeedback = false)
        }
    }
    // Storage and the clock are fixed in Android's settings: check again on coming back.
    LifecycleResumeEffect(viewModel) {
        viewModel.checkStorage()
        viewModel.checkClock()
        onPauseOrDispose { }
    }

    val firstRowModifier = if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier

    SettingsPage(
        title = stringResource(R.string.check_everything_title),
        subtitle = stringResource(R.string.check_everything_subtitle)
    ) {
        // Every row, in the words shown here, for a helper's page (Ask a helper).
        val report = mutableListOf<WebsiteHelpReportRow>()
        SettingsGroupCard {
            val sourcesState = sources
            CheckRow(
                key = "sources",
                report = report,
                title = stringResource(R.string.check_sources_title),
                tone = sourcesState?.tone ?: CheckTone.CHECKING,
                message = when (sourcesState) {
                    null -> stringResource(R.string.check_status_checking)
                    SourcesCheck.NoneAdded -> stringResource(R.string.check_sources_none)
                    is SourcesCheck.Answering -> pluralStringResource(
                        R.plurals.check_sources_answering, sourcesState.count, sourcesState.count
                    )
                    is SourcesCheck.NotAnswering -> if (sourcesState.names.size == 1) {
                        stringResource(R.string.check_sources_one_failing, sourcesState.names.first())
                    } else {
                        val others = sourcesState.names.size - 1
                        pluralStringResource(R.plurals.check_sources_many_failing, others, sourcesState.names.first(), others)
                    }
                },
                actionLabel = when (sourcesState) {
                    SourcesCheck.NoneAdded -> stringResource(R.string.empty_state_add_addon)
                    is SourcesCheck.NotAnswering -> stringResource(R.string.check_action_open_addons)
                    else -> null
                },
                onClick = onNavigateToAddons,
                modifier = firstRowModifier
            )

            CheckRow(
                key = "sync",
                report = report,
                title = stringResource(R.string.check_sync_title),
                tone = sync.tone,
                message = stringResource(
                    when (sync) {
                        SyncCheck.NOT_SET_UP -> R.string.check_sync_not_set_up
                        SyncCheck.CHECKING -> R.string.check_status_checking
                        SyncCheck.IN_SYNC -> R.string.check_sync_in_sync
                        SyncCheck.UNREACHABLE -> R.string.check_sync_unreachable
                        SyncCheck.SIGNED_OUT -> R.string.check_sync_signed_out
                        SyncCheck.VERSION_MISMATCH -> R.string.check_sync_version_mismatch
                    }
                ).let { sentence ->
                    val needsAccount = sync == SyncCheck.SIGNED_OUT || sync == SyncCheck.VERSION_MISMATCH
                    if (needsAccount && onOpenAccount == null) {
                        sentence + " " + stringResource(R.string.check_sync_switch_to_main_profile)
                    } else {
                        sentence
                    }
                },
                actionLabel = when (sync) {
                    SyncCheck.UNREACHABLE -> stringResource(R.string.sources_action_try_again)
                    SyncCheck.SIGNED_OUT, SyncCheck.VERSION_MISMATCH ->
                        onOpenAccount?.let { stringResource(R.string.check_action_open_account) }
                    else -> null
                },
                onClick = when (sync) {
                    SyncCheck.SIGNED_OUT, SyncCheck.VERSION_MISMATCH -> onOpenAccount ?: {}
                    else -> viewModel::checkSync
                }
            )

            val storageState = storage
            CheckRow(
                key = "storage",
                report = report,
                title = stringResource(R.string.check_storage_title),
                tone = storageState?.tone ?: CheckTone.CHECKING,
                message = when {
                    storageState == null -> stringResource(R.string.check_status_checking)
                    storageState.tone == CheckTone.ATTENTION -> stringResource(
                        R.string.check_storage_low, Formatter.formatShortFileSize(context, storageState.freeBytes)
                    )
                    else -> stringResource(R.string.check_storage_ok, Formatter.formatShortFileSize(context, storageState.freeBytes))
                },
                actionLabel = stringResource(R.string.check_action_open_storage)
                    .takeIf { storageState?.tone == CheckTone.ATTENTION },
                onClick = {
                    if (storageState?.tone == CheckTone.ATTENTION) {
                        openSystemSettings(context, Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
                    } else {
                        viewModel.checkStorage()
                    }
                }
            )

            val updateCheck = update.check()
            CheckRow(
                key = "update",
                report = report,
                title = stringResource(R.string.check_update_title),
                tone = updateCheck.tone,
                message = when (updateCheck) {
                    UpdateCheck.CHECKING -> stringResource(R.string.check_status_checking)
                    UpdateCheck.DOWNLOADING -> stringResource(R.string.check_update_downloading)
                    UpdateCheck.AVAILABLE -> stringResource(
                        R.string.check_update_available, update.update?.title ?: update.update?.tag.orEmpty()
                    )
                    UpdateCheck.FAILED -> stringResource(R.string.check_update_failed)
                    UpdateCheck.UP_TO_DATE -> stringResource(R.string.check_update_ok)
                },
                actionLabel = when (updateCheck) {
                    UpdateCheck.AVAILABLE -> stringResource(R.string.check_action_download)
                    UpdateCheck.FAILED -> stringResource(R.string.sources_action_try_again)
                    else -> null
                },
                onClick = {
                    when (updateCheck) {
                        UpdateCheck.AVAILABLE -> updateViewModel.downloadUpdate()
                        UpdateCheck.CHECKING, UpdateCheck.DOWNLOADING -> Unit
                        else -> updateViewModel.checkForUpdates(force = true, showNoUpdateFeedback = false)
                    }
                }
            )

            CheckRow(
                key = "clock",
                report = report,
                title = stringResource(R.string.check_clock_title),
                tone = clock.tone,
                message = when (val state = clock) {
                    ClockCheck.Checking -> stringResource(R.string.check_status_checking)
                    ClockCheck.Right -> stringResource(R.string.check_clock_right)
                    ClockCheck.FarOut -> stringResource(R.string.check_clock_far_out)
                    ClockCheck.Unreachable -> stringResource(R.string.check_clock_unreachable)
                    is ClockCheck.Off -> stringResource(
                        if (state.skewMs > 0) R.string.check_clock_ahead else R.string.check_clock_behind,
                        skewText(state.skewMs)
                    )
                },
                actionLabel = when (clock) {
                    is ClockCheck.Off, ClockCheck.FarOut -> stringResource(R.string.check_action_open_date_settings)
                    ClockCheck.Unreachable -> stringResource(R.string.sources_action_try_again)
                    else -> null
                },
                onClick = {
                    when (clock) {
                        is ClockCheck.Off, ClockCheck.FarOut -> openSystemSettings(context, Settings.ACTION_DATE_SETTINGS)
                        else -> viewModel.checkClock()
                    }
                }
            )
        }

        val helpAddons by viewModel.helpAddons.collectAsStateWithLifecycle()
        val helpReport = WebsiteHelpReport(rows = report.toList(), addons = helpAddons, appVersion = BuildConfig.VERSION_NAME)
        LaunchedEffect(helpReport) { viewModel.updateHelpReport(helpReport) }
        // Get help needs a paired website, so it's hidden otherwise.
        if (viewModel.helpAvailable) {
            val help by viewModel.help.collectAsStateWithLifecycle()
            AskHelperSection(
                state = help,
                onStart = { viewModel.startHelp(helpReport) },
                onStop = viewModel::stopHelp,
                onDismissFailure = viewModel::dismissHelpFailure
            )
        }
    }
}

/** One check: a title, a green or amber mark (an icon too, not colour alone) and the sentence. */
@Composable
private fun CheckRow(
    key: String,
    report: MutableList<WebsiteHelpReportRow>,
    title: String,
    tone: CheckTone,
    message: String,
    actionLabel: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    report += WebsiteHelpReportRow(
        key = key,
        tone = when (tone) {
            CheckTone.GOOD -> "good"
            CheckTone.ATTENTION -> "attention"
            CheckTone.CHECKING -> "checking"
        },
        title = title,
        detail = message
    )
    SettingsActionRow(
        title = title,
        subtitle = message,
        value = actionLabel ?: stringResource(
            when (tone) {
                CheckTone.GOOD -> R.string.check_status_good
                CheckTone.ATTENTION -> R.string.check_status_attention
                CheckTone.CHECKING -> R.string.check_status_checking
            }
        ).takeUnless { tone == CheckTone.CHECKING },
        onClick = onClick,
        titleTrailingIcon = when (tone) {
            CheckTone.GOOD -> Icons.Default.CheckCircle
            CheckTone.ATTENTION -> Icons.Default.Warning
            CheckTone.CHECKING -> Icons.Default.Refresh
        },
        titleTrailingIconTint = when (tone) {
            CheckTone.GOOD -> FetchTheme.colors.Success
            CheckTone.ATTENTION -> FetchTheme.colors.Warning
            CheckTone.CHECKING -> FetchTheme.colors.TextSecondary
        },
        valueColor = if (tone == CheckTone.ATTENTION) FetchTheme.colors.Warning else FetchTheme.colors.TextSecondary,
        modifier = modifier
    )
}

/** The Updates row, from the activity's update state. */
private enum class UpdateCheck(val tone: CheckTone) {
    CHECKING(CheckTone.CHECKING),
    DOWNLOADING(CheckTone.CHECKING),
    AVAILABLE(CheckTone.ATTENTION),
    FAILED(CheckTone.ATTENTION),
    UP_TO_DATE(CheckTone.GOOD)
}

private fun UpdateUiState.check(): UpdateCheck = when {
    isDownloading -> UpdateCheck.DOWNLOADING
    isChecking -> UpdateCheck.CHECKING
    isUpdateAvailable && update != null -> UpdateCheck.AVAILABLE
    checkFailed -> UpdateCheck.FAILED
    else -> UpdateCheck.UP_TO_DATE
}

@Composable
private fun skewText(skewMs: Long): String {
    val (amount, unit) = skewAmount(skewMs)
    return pluralStringResource(
        when (unit) {
            SkewUnit.MINUTES -> R.plurals.check_duration_minutes
            SkewUnit.HOURS -> R.plurals.check_duration_hours
            SkewUnit.DAYS -> R.plurals.check_duration_days
        },
        amount,
        amount
    )
}

/** Opens one of Android's settings screens, or its main settings where a TV lacks that one. */
private fun openSystemSettings(context: Context, action: String) {
    val opened = runCatching {
        context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (!opened) {
        runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

/**
 * Ask a helper: Get help shows a short code; someone at the Fetch website enters it and sees this
 * screen, for an hour or until Stop.
 */
@Composable
private fun AskHelperSection(
    state: HelpState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onDismissFailure: () -> Unit
) {
    SettingsGroupCard(
        title = stringResource(R.string.help_section_title),
        subtitle = stringResource(R.string.help_section_subtitle)
    ) {
        when (state) {
            HelpState.Off -> SettingsActionRow(
                title = stringResource(R.string.help_get_help),
                subtitle = stringResource(R.string.help_get_help_sub),
                onClick = onStart
            )
            HelpState.Starting -> SettingsActionRow(
                title = stringResource(R.string.help_get_help),
                subtitle = stringResource(R.string.help_starting),
                enabled = false,
                onClick = {}
            )
            HelpState.Failed -> SettingsActionRow(
                title = stringResource(R.string.help_get_help),
                subtitle = stringResource(R.string.help_failed),
                titleTrailingIcon = Icons.Default.Warning,
                titleTrailingIconTint = FetchTheme.colors.Warning,
                onClick = {
                    onDismissFailure()
                    onStart()
                }
            )
            is HelpState.Waiting -> {
                SettingsActionRow(
                    title = stringResource(R.string.help_code_title, state.code),
                    subtitle = state.helpUrl?.let { stringResource(R.string.help_code_sub, it) }
                        ?: stringResource(R.string.help_code_sub_no_link),
                    trailingIcon = Icons.Default.Close,
                    value = stringResource(R.string.help_stop),
                    onClick = onStop
                )
            }
            is HelpState.Connected -> SettingsActionRow(
                title = stringResource(R.string.help_connected_title, state.helperName),
                subtitle = stringResource(R.string.help_connected_sub),
                trailingIcon = Icons.Default.Close,
                value = stringResource(R.string.help_stop),
                onClick = onStop
            )
        }
    }
}
