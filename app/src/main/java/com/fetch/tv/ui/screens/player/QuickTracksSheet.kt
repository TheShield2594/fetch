@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.domain.model.Subtitle
import com.fetch.tv.ui.theme.FetchTheme

/** A row of the quick audio and subtitles sheet (#772). */
internal sealed interface QuickTrackRow {
    val key: String
    val selected: Boolean

    data class Header(override val key: String, val audio: Boolean) : QuickTrackRow {
        override val selected: Boolean get() = false
    }
    data class Audio(val track: TrackInfo, override val selected: Boolean) : QuickTrackRow {
        override val key: String get() = "audio:${track.index}"
    }
    data class SubtitlesOff(override val selected: Boolean) : QuickTrackRow {
        override val key: String get() = "sub:off"
    }
    data class SubtitleTrack(val track: TrackInfo, override val selected: Boolean) : QuickTrackRow {
        override val key: String get() = "sub:${track.index}"
    }
    data class AddonSubtitle(val subtitle: Subtitle) : QuickTrackRow {
        override val key: String get() = "addon:${subtitle.url}"
        override val selected: Boolean get() = true
    }
    data object MoreSubtitles : QuickTrackRow {
        override val key: String get() = "sub:more"
        override val selected: Boolean get() = false
    }
}

/**
 * The rows of the quick sheet, kept free of Compose so they can be tested: every audio track,
 * then Off, the embedded subtitles, the addon subtitle in use (if any) and a way on to the full
 * subtitle panel for the rest.
 */
internal fun quickTrackRows(
    audioTracks: List<TrackInfo>,
    selectedAudioIndex: Int,
    subtitleTracks: List<TrackInfo>,
    selectedSubtitleIndex: Int,
    selectedAddonSubtitle: Subtitle?
): List<QuickTrackRow> = buildList {
    if (audioTracks.isNotEmpty()) {
        add(QuickTrackRow.Header("header:audio", audio = true))
        audioTracks.forEach { add(QuickTrackRow.Audio(it, selected = it.index == selectedAudioIndex)) }
    }
    add(QuickTrackRow.Header("header:subtitles", audio = false))
    add(QuickTrackRow.SubtitlesOff(selected = selectedSubtitleIndex < 0 && selectedAddonSubtitle == null))
    subtitleTracks.forEach {
        add(QuickTrackRow.SubtitleTrack(it, selected = selectedAddonSubtitle == null && it.index == selectedSubtitleIndex))
    }
    selectedAddonSubtitle?.let { add(QuickTrackRow.AddonSubtitle(it)) }
    add(QuickTrackRow.MoreSubtitles)
}

/**
 * Audio and subtitles in one short list, opened by a long press of OK while the controls are
 * hidden (#772), so a change takes a press or two instead of a trip through the controls and
 * the full panels. A pick keeps the sheet open, as in the full panels; Back or Close closes it.
 */
@Composable
internal fun QuickTracksSheet(
    visible: Boolean,
    audioTracks: List<TrackInfo>,
    selectedAudioIndex: Int,
    subtitleTracks: List<TrackInfo>,
    selectedSubtitleIndex: Int,
    selectedAddonSubtitle: Subtitle?,
    onAudioSelected: (Int) -> Unit,
    onSubtitleSelected: (Int) -> Unit,
    onSubtitlesOff: () -> Unit,
    onMoreSubtitles: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rows = remember(audioTracks, selectedAudioIndex, subtitleTracks, selectedSubtitleIndex, selectedAddonSubtitle) {
        quickTrackRows(audioTracks, selectedAudioIndex, subtitleTracks, selectedSubtitleIndex, selectedAddonSubtitle)
    }
    val listState = rememberLazyListState()
    val initialFocusRequester = remember { FocusRequester() }
    var panelHasFocus by remember { mutableStateOf(false) }
    // Focus starts on the audio track in use, else the first choice.
    val initialKey = rows.firstOrNull { it is QuickTrackRow.Audio && it.selected }?.key
        ?: rows.firstOrNull { it !is QuickTrackRow.Header }?.key

    LaunchedEffect(visible) {
        if (!visible) {
            panelHasFocus = false
            return@LaunchedEffect
        }
        val index = rows.indexOfFirst { it.key == initialKey }.coerceAtLeast(0)
        listState.scrollToItem(index)
        repeat(30) {
            withFrameNanos { }
            if (panelHasFocus) return@LaunchedEffect
            runCatching { initialFocusRequester.requestFocus() }
        }
    }

    PlayerSidePanel(visible = visible, width = PlayerPanelWidth.List, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged { panelHasFocus = it.hasFocus }
        ) {
            PlayerPanelHeader(
                title = stringResource(R.string.playback_page_audio_subtitles),
                onClose = onDismiss
            )
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = FetchTheme.spacing.sm),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(items = rows, key = { it.key }) { row ->
                    val focusModifier = if (row.key == initialKey) {
                        Modifier.focusRequester(initialFocusRequester)
                    } else {
                        Modifier
                    }
                    when (row) {
                        is QuickTrackRow.Header -> Text(
                            text = stringResource(if (row.audio) R.string.audio_dialog_title else R.string.subtitle_dialog_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = FetchTheme.colors.Player.TextTertiary,
                            modifier = Modifier.padding(top = FetchTheme.spacing.sm)
                        )
                        is QuickTrackRow.Audio -> QuickTrackChoice(
                            title = if (row.track.describesVideo) {
                                stringResource(R.string.player_track_audio_description, row.track.name)
                            } else {
                                row.track.name
                            },
                            detail = joinPlayerMeta(
                                row.track.codec,
                                TrackLabels.channelLayout(row.track.channelCount),
                                if (row.track.isCommentary) stringResource(R.string.player_track_commentary) else null
                            ),
                            selected = row.selected,
                            enabled = row.track.isSupported,
                            onClick = { onAudioSelected(row.track.index) },
                            modifier = focusModifier
                        )
                        is QuickTrackRow.SubtitlesOff -> QuickTrackChoice(
                            title = stringResource(R.string.subtitle_mode_off),
                            detail = "",
                            selected = row.selected,
                            onClick = onSubtitlesOff,
                            modifier = focusModifier
                        )
                        is QuickTrackRow.SubtitleTrack -> QuickTrackChoice(
                            title = row.track.name,
                            detail = joinPlayerMeta(
                                row.track.codec,
                                if (row.track.isForced) stringResource(R.string.sub_forced_lang) else null,
                                if (row.track.isSdh) stringResource(R.string.player_track_sdh) else null
                            ),
                            selected = row.selected,
                            onClick = { onSubtitleSelected(row.track.index) },
                            modifier = focusModifier
                        )
                        is QuickTrackRow.AddonSubtitle -> QuickTrackChoice(
                            title = Subtitle.languageCodeToName(PlayerSubtitleUtils.normalizeLanguageCode(row.subtitle.lang)),
                            detail = joinPlayerMeta(row.subtitle.addonName, row.subtitle.releaseName),
                            selected = true,
                            onClick = {},
                            modifier = focusModifier
                        )
                        QuickTrackRow.MoreSubtitles -> QuickTrackChoice(
                            title = stringResource(R.string.player_quick_tracks_more_subtitles),
                            detail = "",
                            selected = false,
                            onClick = onMoreSubtitles,
                            modifier = focusModifier
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickTrackChoice(
    title: String,
    detail: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Card(
        onClick = { if (enabled) onClick() },
        modifier = modifier
            .playerChoiceSemantics(selected = selected)
            .fillMaxWidth(),
        colors = playerChoiceRowColors(selected = selected),
        shape = CardDefaults.shape(RoundedCornerShape(FetchTheme.radii.md)),
        border = playerChoiceRowBorder(),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = playerChoiceRowContentColor(selected = selected),
                    maxLines = 1
                )
                if (detail.isNotBlank()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) FetchTheme.colors.OnSelectedRowMuted else FetchTheme.colors.TextTertiary,
                        maxLines = 1
                    )
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = FetchTheme.colors.OnSelectedRow
                )
            }
        }
    }
}

/** When a held OK counts as a long press (#772), kept free of Android so it can be tested. */
internal object QuickTracksKeyRules {
    /**
     * The first repeat of a held key arrives after the system's long-press timeout (about half a
     * second); some remotes flag the long press without repeating.
     */
    fun isLongPress(repeatCount: Int, flaggedLongPress: Boolean): Boolean = flaggedLongPress || repeatCount >= 1
}
