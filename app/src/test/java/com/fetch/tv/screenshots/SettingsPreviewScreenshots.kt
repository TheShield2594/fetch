package com.fetch.tv.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import com.fetch.tv.data.local.SubtitleStyleSettings
import com.fetch.tv.domain.model.ContinueWatchingCardStyle
import com.fetch.tv.ui.screens.settings.ContinueWatchingCardSample
import com.fetch.tv.ui.screens.settings.LocalSettingsPreview
import com.fetch.tv.ui.screens.settings.LocalSettingsPreviewPage
import com.fetch.tv.ui.screens.settings.SettingsCategory
import com.fetch.tv.ui.screens.settings.SettingsPreviewLayout
import com.fetch.tv.ui.screens.settings.SettingsPreviewPanel
import com.fetch.tv.ui.screens.settings.SettingsPreviewSample
import com.fetch.tv.ui.screens.settings.SettingsPreviewState
import com.fetch.tv.ui.screens.settings.SettingsToggleRow
import com.fetch.tv.ui.screens.settings.SliderSettingsItem
import com.fetch.tv.ui.screens.settings.SubtitleStyleSample
import androidx.compose.material.icons.filled.Home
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
 * Renders the Settings preview panel (#898) beside a few rows, with one focused, as the README
 * screenshots are rendered. Opt-in: `FETCH_SCREENSHOTS=1 ./gradlew :app:testDebugUnitTest
 * --tests '*SettingsPreviewScreenshots*'` writes PNGs to app/build/screenshots/.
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

    @Test
    fun subtitles() = render("settings-preview-subtitles", focus = "Size") {
        val style = SubtitleStyleSettings(useSystemCaptionStyle = false, size = 140, bold = true)
        SettingsPreviewSample(sample = { SubtitleStyleSample(style) }) {
            SliderSettingsItem(
                title = "Size", value = style.size, valueText = "${style.size}%",
                minValue = 50, maxValue = 200, step = 10, onValueChange = {}
            )
            SettingsToggleRow(
                title = "Bold", subtitle = "Draws subtitle text in a heavier weight, easier to read over busy pictures.",
                checked = true, onToggle = {}
            )
        }
    }

    @Test
    fun continueWatching() = render("settings-preview-continue-watching", focus = "Episode thumbnails") {
        SettingsPreviewSample(
            sample = {
                ContinueWatchingCardSample(ContinueWatchingCardStyle.CARD, 126, 189, -1, useEpisodeThumbnails = true)
            }
        ) {
            SettingsToggleRow(
                title = "Episode thumbnails",
                subtitle = "Show the episode's own still on Continue Watching cards rather than the show's artwork, so you can tell where you are at a glance.",
                checked = true, onToggle = {}
            )
        }
    }

    @Test
    fun hero() = render("settings-preview-hero", focus = null) {
        SettingsToggleRow(title = "Bold", subtitle = "Heavier subtitle text.", checked = false, onToggle = {})
    }

    private fun render(name: String, focus: String?, rows: @Composable () -> Unit) {
        compose.setContent {
            FetchTheme {
                val state = remember { SettingsPreviewState() }
                SettingsPreviewLayout(
                    state = state,
                    panel = { modifier ->
                        SettingsPreviewPanel(
                            state = state,
                            paneFocused = focus != null,
                            entryTitle = "Subtitles",
                            entryIcon = androidx.compose.material.icons.Icons.Default.Home,
                            entryRawIcon = null,
                            tracked = emptySet(),
                            changed = emptySet(),
                            modifier = modifier
                        )
                    }
                ) {
                    CompositionLocalProvider(
                        LocalSettingsPreview provides state,
                        LocalSettingsPreviewPage provides SettingsCategory.PLAYBACK_SUBTITLES
                    ) {
                        Column(
                            Modifier.fillMaxSize().background(FetchTheme.colors.Background).padding(FetchTheme.spacing.lg),
                            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
                        ) { rows() }
                    }
                }
            }
        }
        repeat(3) {
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        if (focus != null) {
            runCatching { compose.onNodeWithText(focus).requestFocus() }
                .recoverCatching { compose.onNodeWithContentDescription(focus).requestFocus() }
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { root.draw(Canvas(bitmap)) }
        val out = File(System.getProperty("user.dir"), "build/screenshots/$name.png").canonicalFile
        out.parentFile?.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Wrote $out")
    }
}
