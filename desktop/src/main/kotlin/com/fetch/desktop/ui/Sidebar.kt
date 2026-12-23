package com.fetch.desktop.ui

import androidx.compose.animation.core.snap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import com.fetch.desktop.i18n.tr
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.fetch.desktop.data.DesktopProfile
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Collapsed width; the page content starts after it. */
val SidebarWidth = 88.dp
private val SidebarExpandedWidth = 240.dp

data class SidebarItem(val label: String, val icon: ImageVector, val selected: Boolean, val onClick: () -> Unit)

/**
 * The TV app's floating sidebar: icons on the page's edge, the current page filled in red. With
 * the pointer or the keyboard on it, it opens over the page and shows each label.
 */
@Composable
fun Sidebar(
    items: List<SidebarItem>,
    modifier: Modifier = Modifier,
    profile: DesktopProfile? = null,
    onProfile: () -> Unit = {},
    /** A kids profile: Switch profile leads the sidebar instead of sitting at the bottom, as on TV. */
    profileFirst: Boolean = false
) {
    val interaction = remember { MutableInteractionSource() }
    val pointed by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    // The keyboard on it opens it as the pointer does.
    val expanded = pointed || (focused && KeyboardFocus.visible)
    val width by animateDpAsState(if (expanded) SidebarExpandedWidth.withText() else SidebarWidth, if (FetchPalette.ReduceMotion) snap() else tween(180))
    // On the whole rail, so the profile entry at the bottom (outside the column) answers too.
    val focusManager = LocalFocusManager.current
    Box(
        modifier
            .onFocusChanged { focused = it.hasFocus }
            .railArrowKeys(focusManager)
            .fillMaxHeight()
            .width(width)
            .hoverable(interaction)
            .background(
                if (expanded) {
                    Brush.horizontalGradient(listOf(FetchPalette.Background.copy(alpha = 0.95f), FetchPalette.Background.copy(alpha = 0.9f)))
                } else {
                    Brush.horizontalGradient(listOf(FetchPalette.Background.copy(alpha = 0.8f), FetchPalette.Background.copy(alpha = 0.4f)))
                }
            )
    ) {
        Column(Modifier.padding(top = 28.dp, start = 18.dp, end = 18.dp)) {
            // The dog alone while the rail is narrow: the name squeezed into 52dp is too small to
            // read. Opened, the dot-matrix wordmark joins it, and the dog stays put.
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.height(36.dp).padding(start = 8.dp)
            ) {
                FetchMark(size = 36.dp)
                if (expanded) FetchWordmark(height = com.fetch.tv.ui.brand.Wordmark.RAIL_HEIGHT_DP.dp)
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(top = 48.dp)
            ) {
                if (profile != null && profileFirst) {
                    ProfileEntry(profile, expanded, onProfile, Modifier.padding(bottom = 14.dp))
                }
                // The current page's entry is where Left from a row lands (see LocalRailFocus).
                val rail = LocalRailFocus.current
                items.forEach { item ->
                    SidebarEntry(item, expanded, if (item.selected && rail != null) Modifier.focusRequester(rail) else Modifier)
                }
            }
        }
        // The profile at the bottom, as on TV: click to switch.
        if (profile != null && !profileFirst) {
            ProfileEntry(profile, expanded, onProfile, Modifier.align(Alignment.BottomStart).padding(start = 18.dp, end = 18.dp, bottom = 28.dp))
        }
    }
}

@Composable
private fun ProfileEntry(profile: DesktopProfile, expanded: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .hoverable(interaction)
            .named("${tr("Switch profile")}, ${profile.name}")
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
    ) {
        Box(
            Modifier.size(52.dp).clip(CircleShape).border(if (hovered) 3.dp else 0.dp, Color.White, CircleShape)
                .fetchFocusRing(focused, CircleShape).padding(4.dp)
        ) { ProfileAvatar(profile, 44.dp) }
        AnimatedVisibility(visible = expanded, enter = fadeIn(), exit = fadeOut()) {
            Column {
                Text(profile.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(tr("Switch profile"), color = FetchPalette.TextMuted, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SidebarEntry(item: SidebarItem, expanded: Boolean, focus: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(14.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(focus)
            .hoverable(interaction)
            .choice(item.selected, Role.Tab)
            .clickable(interactionSource = interaction, indication = null, role = Role.Tab, onClick = item.onClick)
            .pointerHoverIcon(PointerIcon.Hand)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(52.dp)
                .clip(shape)
                .background(
                    when {
                        hovered -> Color.White
                        item.selected -> FetchPalette.AccentDim
                        else -> Color.Transparent
                    }
                )
                .then(if (hovered) Modifier.border(2.dp, Color.White, shape) else Modifier)
                // The keyboard's ring, on the glyph's tile as the TV rail draws it.
                .fetchFocusRing(focused, shape)
        ) {
            Icon(
                item.icon,
                contentDescription = item.label,
                tint = when {
                    hovered -> Color.Black
                    item.selected -> FetchPalette.Accent
                    else -> FetchPalette.TextSecondary
                },
                modifier = Modifier.size(26.dp)
            )
        }
        AnimatedVisibility(visible = expanded, enter = fadeIn(), exit = fadeOut()) {
            Text(
                item.label,
                color = if (hovered || item.selected) Color.White else FetchPalette.TextSecondary,
                fontSize = 18.sp,
                fontWeight = if (hovered || item.selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1
            )
        }
    }
}
