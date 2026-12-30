package com.fetch.tv.ui.screens.player

import com.fetch.tv.ui.theme.FetchMotion
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.components.FetchFocusSpec
import com.fetch.tv.ui.theme.FetchTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.disabled

/**
 * How wide a side panel is, by what it holds. Every player panel picks one of these rather than
 * a width of its own (#938).
 */
internal enum class PlayerPanelWidth(val width: Dp) {
    /**
     * Single-list panels (Sources, Queue, Episodes): a little over half the screen, so the paused
     * frame stays readable beside the list instead of two thirds of it going behind the panel.
     */
    List(520.dp),

    /** Two-column panels (Audio's tracks beside its options, the subtitle rails) need this much. */
    Detail(640.dp)
}

internal val PlayerSidePanelContentPadding = 20.dp

/**
 * The end-edge panel frame every player panel shares: a scrim, a slide in from the end edge, the
 * panel surface, and a focus trap so D-pad moves stay inside the panel while it is open. Back is
 * handled by the player screen, which closes an open panel before anything else and gives focus
 * back to the button that opened it. Content starts with a [PlayerPanelHeader].
 */
@Composable
internal fun PlayerSidePanel(
    visible: Boolean,
    width: PlayerPanelWidth,
    modifier: Modifier = Modifier,
    scrimColor: Color = FetchTheme.colors.Player.ScrimLight,
    content: @Composable BoxScope.() -> Unit
) {
    // The panel sits on the end edge, so it slides in from the right in LTR and the left in RTL.
    val slideSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    Box(modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.quick)),
            exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.quick))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimColor)
            )
        }
        val fullMotion = FetchTheme.fullMotion
        AnimatedVisibility(
            visible = visible,
            // Drawer curve for the slide; reduced motion fades the panel in place instead.
            enter = if (fullMotion) {
                slideInHorizontally(
                    animationSpec = tween(FetchMotion.tokens.durations.enter, easing = FetchMotion.tokens.easings.drawer),
                    initialOffsetX = { it * slideSign }
                )
            } else {
                fadeIn(animationSpec = FetchMotion.enterTween())
            },
            exit = if (fullMotion) {
                slideOutHorizontally(
                    animationSpec = tween(FetchMotion.tokens.durations.exit, easing = FetchMotion.tokens.easings.drawer),
                    targetOffsetX = { it * slideSign }
                )
            } else {
                fadeOut(animationSpec = FetchMotion.exitTween())
            },
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(width.width)
                    .playerSidePanelFocusTrap(open = visible)
                    // Start corners face the video in both directions; the end edge is the screen's.
                    .clip(RoundedCornerShape(topStart = FetchTheme.radii.xl, bottomStart = FetchTheme.radii.xl))
                    .background(FetchTheme.colors.BackgroundElevated)
                    .padding(horizontal = PlayerSidePanelContentPadding, vertical = FetchTheme.spacing.xl),
                content = content
            )
        }
    }
}

/**
 * The title row every side panel opens with: one title style, any panel actions, then Close at
 * the end edge. Close is on every panel, as well as Back, so each panel has a focusable anchor
 * even when its list is empty or still loading. [closeModifier] is for panels that aim focus at
 * Close or route D-pad moves from it.
 */
@Composable
internal fun PlayerPanelHeader(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    closeModifier: Modifier = Modifier,
    /** The Close button's text; each panel keeps its own string, so its translations stand. */
    closeLabel: String = stringResource(R.string.sources_close),
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = FetchTheme.spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PlayerPanelTitle(text = title, modifier = Modifier.weight(1f))
        actions()
        DialogButton(
            text = closeLabel,
            onClick = onClose,
            isPrimary = false,
            modifier = closeModifier
        )
    }
}

/** The title style shared by the side panels and the small choice dialogs. */
@Composable
internal fun PlayerPanelTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall,
        color = FetchTheme.colors.Player.TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

/**
 * Keeps focus inside the panel while [open]. Once the panel starts closing the trap lets go, so
 * the screen can move focus back to the button that opened it during the exit animation.
 */
@Composable
internal fun Modifier.playerSidePanelFocusTrap(open: Boolean): Modifier {
    val isOpen by rememberUpdatedState(open)
    return this
        .focusProperties {
            onExit = { if (isOpen) cancelFocusChange() }
        }
        .focusGroup()
}

/**
 * A pick in a player list (a track, an option, a mode chip, a colour): TalkBack reads it as a
 * radio button and says whether it is the one in use, instead of the fill colour alone (#739).
 */
internal fun Modifier.playerChoiceSemantics(selected: Boolean, role: Role = Role.RadioButton): Modifier =
    semantics {
        this.selected = selected
        this.role = role
    }

/**
 * The fill for a choice row in a panel or a choice dialog: the selected row is
 * [FetchTheme.colors.SelectedRow] whether or not it has focus, others are clear. Focus is the
 * ring from [playerChoiceRowBorder], so selected and focused never trade colours (#938).
 */
@Composable
internal fun playerChoiceRowColors(selected: Boolean) = CardDefaults.colors(
    containerColor = if (selected) FetchTheme.colors.SelectedRow else Color.Transparent,
    focusedContainerColor = if (selected) FetchTheme.colors.SelectedRow else Color.Transparent
)

/** Text and icon colour on a choice row, to pair with [playerChoiceRowColors]. */
@Composable
internal fun playerChoiceRowContentColor(selected: Boolean): Color =
    if (selected) FetchTheme.colors.OnSelectedRow else FetchTheme.colors.Player.TextPrimary

/**
 * The focus ring for a choice row; at rest the row has no outline. Pass whether the row is
 * [selected]: where the ring would blend into the selected fill, it is drawn a gap outside it.
 */
@Composable
internal fun playerChoiceRowBorder(selected: Boolean) = CardDefaults.border(
    border = Border(
        border = BorderStroke(FetchTheme.strokes.focus, Color.Transparent),
        shape = RoundedCornerShape(FetchTheme.radii.md)
    ),
    focusedBorder = FetchFocusSpec.border(
        shape = RoundedCornerShape(FetchTheme.radii.md),
        focusedFill = if (selected) FetchTheme.colors.SelectedRow else null
    )
)

/**
 * One pick in a player list or choice dialog (the small dialogs, the quick audio and subtitles
 * sheet): the side panels' selected-row style, a check on the row in use, and an optional
 * [detail] line under the label. A row that isn't [enabled] is shown but does nothing.
 */
@Composable
internal fun PlayerChoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    enabled: Boolean = true
) {
    // An unavailable row reads as such: dimmed, and disabled for TalkBack. It still takes focus,
    // so the list can be scrolled through it.
    val contentColor = if (enabled) playerChoiceRowContentColor(selected = selected) else FetchTheme.colors.TextTertiary
    androidx.tv.material3.Card(
        onClick = { if (enabled) onClick() },
        modifier = modifier
            .playerChoiceSemantics(selected = selected)
            .then(if (enabled) Modifier else Modifier.semantics { disabled() })
            .fillMaxWidth(),
        colors = playerChoiceRowColors(selected = selected),
        shape = CardDefaults.shape(shape = RoundedCornerShape(FetchTheme.radii.md)),
        border = playerChoiceRowBorder(selected = selected),
        scale = androidx.tv.material3.CardScale.None
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FetchTheme.spacing.lg),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            androidx.compose.foundation.layout.Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = contentColor
                )
                if (!detail.isNullOrBlank()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) FetchTheme.colors.OnSelectedRowMuted else FetchTheme.colors.TextTertiary
                    )
                }
            }
            if (selected) {
                androidx.tv.material3.Icon(
                    imageVector = androidx.compose.material.icons.Icons.Default.Check,
                    contentDescription = stringResource(R.string.cd_selected),
                    tint = contentColor,
                    modifier = Modifier.size(FetchTheme.spacing.xl)
                )
            }
        }
    }
}
