package com.fetch.tv.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import com.fetch.tv.R
import com.fetch.tv.data.local.SubtitleStyleSettings
import com.fetch.tv.domain.model.ContinueWatchingCardStyle
import com.fetch.tv.ui.screens.settings.ContinueWatchingCardSample
import com.fetch.tv.ui.screens.settings.LocalSettingsPreview
import com.fetch.tv.ui.screens.settings.LocalSettingsPreviewPage
import com.fetch.tv.ui.screens.settings.SettingsCategory
import com.fetch.tv.ui.screens.settings.SettingsPage
import com.fetch.tv.ui.screens.settings.SettingsPreviewLayout
import com.fetch.tv.ui.screens.settings.SettingsPreviewPanel
import com.fetch.tv.ui.screens.settings.SettingsPreviewSample
import com.fetch.tv.ui.screens.settings.SettingsPreviewState
import com.fetch.tv.ui.screens.settings.SettingsSearchKey
import com.fetch.tv.ui.screens.settings.SettingsToggleRow
import com.fetch.tv.ui.screens.settings.SliderSettingsItem
import com.fetch.tv.ui.screens.settings.SubtitleStyleSample
import com.fetch.tv.ui.screens.settings.settingsRailIcon
import com.fetch.tv.ui.theme.FetchComponents
import com.fetch.tv.ui.theme.FetchTheme
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the Settings preview panel (#898) beside a real page of rows, as Settings lays them out:
 * the page scaffold (which names the page for the hero), the rail entry's icon and the change
 * index's keys, so the panel shows defaults and "Changed from default" as the app does. Opt-in:
 * `FETCH_SCREENSHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*SettingsPreviewScreenshots*'`
 * writes PNGs to app/build/screenshots/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w680dp-h540dp-land-television-xhdpi")
class SettingsPreviewScreenshots {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun onlyWhenAsked() {
        assumeTrue("Set FETCH_SCREENSHOTS=1 to render screenshots", System.getenv("FETCH_SCREENSHOTS") != null)
    }

    private val subtitles = SettingsCategory.PLAYBACK_SUBTITLES
    private val size = SettingsSearchKey(subtitles, R.string.sub_size)
    private val bold = SettingsSearchKey(subtitles, R.string.sub_bold)

    // 140% against the default 120%: the change index lists Size as changed, Bold as not.
    private val style = SubtitleStyleSettings(useSystemCaptionStyle = false, size = 140, bold = false)

    @Composable
    private fun SubtitleRows() {
        SettingsPreviewSample(sample = { SubtitleStyleSample(style) }) {
            SliderSettingsItem(
                title = stringResource(R.string.sub_size), value = style.size, valueText = "${style.size}%",
                minValue = 50, maxValue = 200, step = 10, onValueChange = {}
            )
            SettingsToggleRow(
                title = stringResource(R.string.sub_bold), subtitle = stringResource(R.string.sub_bold_sub),
                checked = style.bold, onToggle = {}
            )
        }
    }

    @Test
    fun subtitles() = render("settings-preview-subtitles", focus = R.string.sub_size) { SubtitleRows() }

    @Test
    fun subtitlesDefault() = render("settings-preview-subtitles-default", focus = R.string.sub_bold) { SubtitleRows() }

    @Test
    fun continueWatching() = render(
        "settings-preview-continue-watching",
        focus = R.string.layout_use_episode_thumbnails_cw,
        page = SettingsCategory.LAYOUT
    ) {
        SettingsPreviewSample(
            sample = { ContinueWatchingCardSample(ContinueWatchingCardStyle.CARD, 126, 189, -1, useEpisodeThumbnails = true) }
        ) {
            SettingsToggleRow(
                title = stringResource(R.string.layout_use_episode_thumbnails_cw),
                subtitle = stringResource(R.string.layout_use_episode_thumbnails_cw_sub),
                checked = true, onToggle = {}
            )
        }
    }

    // Focus on the rail: the page's hero.
    @Test
    fun hero() = render("settings-preview-hero", focus = null) { SubtitleRows() }

    private fun render(name: String, focus: Int?, page: SettingsCategory = subtitles, rows: @Composable () -> Unit) {
        compose.setContent {
            FetchTheme {
                val state = remember { SettingsPreviewState() }
                val icon = settingsRailIcon(page, hubPages = emptyList())
                // The screen's background and padding, as SettingsScreen draws the pane on it.
                Box(
                    Modifier.fillMaxSize()
                        .background(FetchTheme.colors.Background)
                        .padding(FetchComponents.tokens.settings.workspacePadding)
                ) {
                    SettingsPreviewLayout(
                        state = state,
                        panel = { modifier ->
                            SettingsPreviewPanel(
                                state = state,
                                paneFocused = focus != null,
                                entryTitle = stringResource(R.string.playback_section_subtitles),
                                entryIcon = icon.icon,
                                entryRawIcon = icon.rawIconRes,
                                tracked = setOf(size, bold),
                                changed = setOf(size),
                                modifier = modifier
                            )
                        }
                    ) {
                        CompositionLocalProvider(
                            LocalSettingsPreview provides state,
                            LocalSettingsPreviewPage provides page
                        ) {
                            SettingsPage(
                                title = stringResource(R.string.playback_section_subtitles),
                                subtitle = stringResource(R.string.playback_section_subtitles_desc)
                            ) { rows() }
                        }
                    }
                }
            }
        }
        repeat(3) {
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        if (focus != null) {
            compose.onNodeWithText(compose.activity.getString(focus)).requestFocus()
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { root.draw(Canvas(bitmap)) }
        val out = File(System.getProperty("user.dir"), "build/screenshots/$name.png").canonicalFile
        out.parentFile?.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
