package com.fetch.tv.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import androidx.tv.material3.Text
import com.fetch.tv.ui.components.FetchButton
import com.fetch.tv.ui.components.FetchChip
import com.fetch.tv.ui.screens.detail.PlayButton
import com.fetch.tv.ui.theme.FetchTheme
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/**
 * The TV's focus states side by side, for review: a selected chip and button at rest beside the
 * focused ones, and a focused Play. Selected is a wash with a white edge; only focus is filled white.
 *
 * Opt-in like [ReadmeScreenshots]: `FETCH_SCREENSHOTS=1 ./gradlew :app:testDebugUnitTest
 * --tests '*FocusStateScreenshots*'` writes PNGs to app/build/screenshots/. Not README images.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class FocusStateScreenshots {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun onlyWhenAsked() {
        assumeTrue("Set FETCH_SCREENSHOTS=1 to render the focus states", System.getenv("FETCH_SCREENSHOTS") != null)
    }

    @Test
    fun chipFocusedBesideSelected() = render("focus-chips", focusOn = "Drama")

    @Test
    fun buttonFocusedBesideSelected() = render("focus-buttons", focusOn = "Episodes")

    @Test
    fun playFocused() = render("focus-play", focusOn = "Play")

    private fun render(name: String, focusOn: String) {
        compose.setContent {
            FetchTheme {
                Column(
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg),
                    modifier = Modifier.fillMaxSize().background(FetchTheme.colors.Background).padding(FetchTheme.spacing.xl)
                ) {
                    Text("Chips: Comedy selected", color = FetchTheme.colors.TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
                        FetchChip("All", selected = false, onClick = {})
                        FetchChip("Comedy", selected = true, onClick = {})
                        FetchChip("Drama", selected = false, onClick = {})
                    }
                    Text("Buttons: Overview selected", color = FetchTheme.colors.TextSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
                        FetchButton(onClick = {}, selected = true) { Text("Overview") }
                        FetchButton(onClick = {}) { Text("Episodes") }
                        FetchButton(onClick = {}) { Text("Cast") }
                    }
                    PlayButton(text = "Play", onClick = {})
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.onNodeWithText(focusOn).requestFocus()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { root.draw(Canvas(bitmap)) }
        val out = File(System.getProperty("user.dir"), "build/screenshots/$name.png").canonicalFile
        out.parentFile?.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Wrote $out (${bitmap.width}x${bitmap.height})")
    }
}
