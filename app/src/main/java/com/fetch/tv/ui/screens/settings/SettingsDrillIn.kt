@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.fetch.tv.ui.theme.FetchMotion
import com.fetch.tv.ui.theme.FetchTheme

/**
 * Where a settings page is in its drill-in tree (#896): the keys of the sub-pages opened from it,
 * outermost first. Empty is the page itself. Every second level in Settings goes through this, so
 * there is one way in (a row with a chevron and a value summary) and one way out (Back, landing on
 * the row that opened the level).
 *
 * Kept free of composition so the rules can be unit tested; the composable host is
 * [SettingsDrillInHost].
 */
@Stable
internal class SettingsDrillInState(initialPath: List<String> = emptyList()) {
    var path: List<String> by mutableStateOf(initialPath)
        private set

    /**
     * The key of the level Back last left, so the level it returns to can put focus on the row that
     * opened it. Cleared once that row has taken focus.
     */
    var returningFrom: String? by mutableStateOf(null)
        private set

    /** The sub-page showing, or null for the page itself. */
    val current: String? get() = path.lastOrNull()

    val depth: Int get() = path.size

    /** Opens [key] one level below the one showing. Opening the level already showing does nothing. */
    fun open(key: String) {
        if (current == key) return
        returningFrom = null
        path = path + key
    }

    /**
     * Goes back one level. Returns whether there was a level to leave, so a Back press nothing here
     * handles carries on to the rail.
     */
    fun back(): Boolean {
        val leaving = current ?: return false
        path = path.dropLast(1)
        returningFrom = leaving
        return true
    }

    /** Shows exactly [path], as a search result or another screen's link does. */
    fun showOnly(path: List<String>) {
        returningFrom = null
        this.path = path
    }

    /** Called once the row that opened [key] has taken focus again. */
    fun returned(key: String) {
        if (returningFrom == key) returningFrom = null
    }

    companion object {
        val Saver: Saver<SettingsDrillInState, ArrayList<String>> = Saver(
            save = { ArrayList(it.path) },
            restore = { SettingsDrillInState(it) }
        )
    }
}

@Composable
internal fun rememberSettingsDrillInState(vararg keys: Any?): SettingsDrillInState =
    rememberSaveable(*keys, saver = SettingsDrillInState.Saver) { SettingsDrillInState() }

/**
 * The titles above the page being shown, outermost first, for its breadcrumb ("Layout › Detail
 * page"). Empty on a page reached straight from the rail.
 */
internal val LocalSettingsBreadcrumb = compositionLocalOf<List<String>> { emptyList() }

/**
 * Whether the Settings pane holds focus, so a drill-in level only takes Back while the user is in
 * it. True outside Settings' pane, where nothing else would take the press.
 */
internal val LocalSettingsPaneFocused = compositionLocalOf { true }

/** The drill-in level a [SettingsDrillInRow] opens its sub-page in. */
internal val LocalSettingsDrillIn = compositionLocalOf<SettingsDrillInHostScope?> { null }

/** What the rows of one level need from the host they open sub-pages in. */
@Stable
internal class SettingsDrillInHostScope(
    val state: SettingsDrillInState,
    private val openerRequesters: MutableMap<String, FocusRequester>
) {
    /** The requester of the row that opens [key]: Back from [key] lands on it. */
    fun openerRequester(key: String): FocusRequester = openerRequesters.getOrPut(key) { FocusRequester() }
}

/**
 * Shows a page or one of its sub-pages in the pane, with the rail still beside it (#896). [content]
 * draws the level for a key, null being the page itself; [titleFor] names a key for the breadcrumb.
 * [rootTitle] is the page's own title, the first crumb on every level below it.
 *
 * Opening a level slides it in from the end, and Back slides it out the way it came (#897); under
 * Reduce motion the levels swap at once. Back from a level puts focus on the row that opened it.
 * [entryFocusRequester] is handed to the level showing, so asking it for focus lands on that level's
 * first row whichever level is up.
 */
@Composable
internal fun SettingsDrillInHost(
    state: SettingsDrillInState,
    rootTitle: String,
    titleFor: @Composable (String) -> String,
    modifier: Modifier = Modifier,
    entryFocusRequester: FocusRequester? = null,
    content: @Composable (key: String?, focusRequester: FocusRequester?) -> Unit
) {
    val openerRequesters = remember(state) { mutableMapOf<String, FocusRequester>() }
    val scope = remember(state, openerRequesters) { SettingsDrillInHostScope(state, openerRequesters) }
    val levelRequesters = remember(state) { mutableMapOf<String, FocusRequester>() }
    val parentCrumbs = LocalSettingsBreadcrumb.current

    // Composed after whatever holds this page, so it is asked first: Back leaves the level before it
    // leaves the pane.
    // Only while the pane has focus: Back on the rail leaves Settings whatever level is showing.
    BackHandler(enabled = state.depth > 0 && LocalSettingsPaneFocused.current) { state.back() }

    // A level just opened takes focus on its first row; a level just returned to, on the row that
    // opened the one left. Asked once a frame for a short while, since the level is still sliding in.
    LaunchedEffect(state.path) {
        val returningFrom = state.returningFrom
        val requester = when {
            returningFrom != null -> openerRequesters[returningFrom]
            state.current != null -> levelRequesters[state.current]
            else -> null
        } ?: return@LaunchedEffect
        val deadline = System.nanoTime() + SETTINGS_DRILL_IN_FOCUS_WINDOW_MS * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (runCatching { requester.requestFocus() }.getOrDefault(false)) break
            withFrameNanos { }
        }
        returningFrom?.let(state::returned)
    }

    val fullMotion = FetchTheme.fullMotion
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var lastDepth by remember(state) { mutableStateOf(state.depth) }
    val crumbsByKey = state.path.mapIndexed { index, key ->
        key to (listOf(rootTitle) + state.path.take(index).map { titleFor(it) })
    }.toMap()

    AnimatedContent(
        targetState = state.current,
        modifier = modifier.fillMaxSize(),
        transitionSpec = {
            val forward = state.depth >= lastDepth
            settingsDrillInTransition(forward = forward, fullMotion = fullMotion, isRtl = isRtl)
        },
        label = "settingsDrillIn"
    ) { key ->
        // Only the level being moved to gets the requesters, so the one sliding out never takes
        // focus or a search result's row.
        val isTarget = key == state.current
        LaunchedEffect(isTarget) { if (isTarget) lastDepth = state.depth }
        val crumbs = if (key == null) parentCrumbs else parentCrumbs + (crumbsByKey[key] ?: listOf(rootTitle))
        CompositionLocalProvider(
            LocalSettingsBreadcrumb provides crumbs,
            LocalSettingsDrillIn provides scope.takeIf { isTarget },
            LocalSettingsRowTarget provides LocalSettingsRowTarget.current.takeIf { isTarget }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // Below the page itself the level's own requester is on its first row; the
                    // entry's goes on the level as a whole, which hands focus to that same row.
                    .then(
                        if (isTarget && key != null && entryFocusRequester != null) {
                            Modifier.focusRequester(entryFocusRequester)
                        } else {
                            Modifier
                        }
                    )
            ) {
                // One per level, remembered in that level's own slot, and registered so the host
                // can hand focus to it once the level is up.
                val levelRequester = remember { FocusRequester() }
                if (key != null) {
                    SideEffect { levelRequesters[key] = levelRequester }
                }
                val requester = when {
                    !isTarget -> null
                    key == null -> entryFocusRequester
                    else -> levelRequester
                }
                content(key, requester)
            }
        }
    }
}

private fun settingsDrillInTransition(forward: Boolean, fullMotion: Boolean, isRtl: Boolean): ContentTransform {
    if (!fullMotion) {
        return EnterTransition.None togetherWith ExitTransition.None
    }
    val durations = FetchMotion.tokens.durations
    val easing = FetchMotion.tokens.easings.out
    // A level opens from the reading end: from the right, or from the left in a right-to-left layout.
    val direction = (if (forward) 1 else -1) * (if (isRtl) -1 else 1)
    return (
        slideInHorizontally(tween(durations.enter, easing = easing)) { width -> direction * width / SETTINGS_DRILL_IN_SLIDE_FRACTION } +
            fadeIn(tween(durations.enter, easing = easing))
        ) togetherWith (
        slideOutHorizontally(tween(durations.exit, easing = easing)) { width -> -direction * width / SETTINGS_DRILL_IN_SLIDE_FRACTION } +
            fadeOut(tween(durations.exit, easing = easing))
        )
}

/**
 * A row that opens a sub-page in the pane (#896): its title, what is set inside as the value
 * ([summary], such as "Standard, Rounded" rather than "Open"), and a chevron. Back from the sub-page
 * lands here again.
 */
@Composable
internal fun SettingsDrillInRow(
    key: String,
    title: String,
    summary: String?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    @RawRes rawIconRes: Int? = null,
    onFocused: () -> Unit = {},
    /**
     * Titles of rows on the sub-page. A search result naming one of them opens the sub-page so the
     * result can land on its row.
     */
    searchTitles: List<String> = emptyList()
) {
    val host = LocalSettingsDrillIn.current
    val target = LocalSettingsRowTarget.current
    if (host != null && target != null && !target.noRow && target.title in searchTitles) {
        LaunchedEffect(target, key) { host.state.open(key) }
    }
    SettingsActionRow(
        title = title,
        subtitle = subtitle,
        value = summary,
        onClick = { host?.state?.open(key) },
        onFocused = {
            host?.state?.returned(key)
            onFocused()
        },
        leadingIcon = icon,
        leadingRawIconRes = rawIconRes,
        modifier = modifier.then(
            if (host != null) Modifier.focusRequester(host.openerRequester(key)) else Modifier
        )
    )
}

/** Long enough for a level sliding in to lay out its first row. */
private const val SETTINGS_DRILL_IN_FOCUS_WINDOW_MS = 600L

/** A drill-in moves a quarter of the pane, enough to read as "in" and "back" without a long trip. */
private const val SETTINGS_DRILL_IN_SLIDE_FRACTION = 4
