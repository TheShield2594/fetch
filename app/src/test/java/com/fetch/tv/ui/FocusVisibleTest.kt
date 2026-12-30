package com.fetch.tv.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.fetch.tv.domain.model.AppTheme
import com.fetch.tv.ui.screens.collection.TmdbActionButton
import com.fetch.tv.ui.screens.player.ColorChip
import com.fetch.tv.ui.screens.player.DialogButton
import com.fetch.tv.ui.screens.player.PlayerChoiceRow
import com.fetch.tv.ui.screens.settings.SettingsChoiceChip
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.createFocusRingStyle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/**
 * Focus must show on a control that is already filled or selected (#1742): each is drawn focused
 * and not, and the two compared. The White theme is the hard case: its accent is the ring's colour.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class FocusVisibleTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun picture(): Bitmap = compose.runOnIdle {
        val view = compose.activity.findViewById<View>(android.R.id.content)
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    /**
     * Pixels along the row through the control's middle, from the page inwards, as distinct
     * colours: the page, then the ring, then (for a light fill) the page again, then the fill.
     */
    private fun edge(bitmap: Bitmap): List<Int> {
        val y = with(compose.density) { (PAD + 16.dp).roundToPx() }
        val steps = mutableListOf<Int>()
        for (x in 0 until with(compose.density) { (PAD + 6.dp).roundToPx() }) {
            val pixel = bitmap.getPixel(x, y)
            if (steps.lastOrNull() != pixel) steps += pixel
        }
        return steps
    }

    private fun edges(theme: AppTheme, control: @Composable (Modifier) -> Unit): Pair<List<Int>, List<Int>> {
        val focus = FocusRequester()
        val other = FocusRequester()
        compose.setContent {
            FetchTheme(appTheme = theme) {
                Column(Modifier.background(PAGE)) {
                    Box(Modifier.padding(PAD)) { control(Modifier.focusRequester(focus)) }
                    SettingsChoiceChip("Other", selected = false, onClick = {}, modifier = Modifier.focusRequester(other))
                }
            }
        }
        compose.runOnIdle { other.requestFocus() }
        val resting = edge(picture())
        compose.runOnIdle { focus.requestFocus() }
        val focused = edge(picture())
        return resting to focused
    }

    private val ring = createFocusRingStyle().solidColor.toArgb()

    /**
     * The ring appears only with focus. With [gap] the fill is the ring's own colour, so what
     * shows focus is the page between the two.
     */
    private fun assertRing(theme: AppTheme, gap: Boolean, control: @Composable (Modifier) -> Unit) {
        val (resting, focused) = edges(theme, control)
        val names = "resting ${resting.map(Integer::toHexString)}, focused ${focused.map(Integer::toHexString)}"
        assertTrue(names, ring in focused)
        if (gap) {
            assertFalse(names, PAGE.toArgb() in resting.drop(1))
            assertTrue(names, PAGE.toArgb() in focused.drop(focused.indexOf(ring) + 1))
        } else {
            assertFalse(names, ring in resting)
        }
    }

    @Test
    fun `a selected settings chip shows focus`() =
        assertRing(AppTheme.WHITE, gap = false) { SettingsChoiceChip("Pick", selected = true, onClick = {}, modifier = it) }

    @Test
    fun `a selected player row shows focus on a pale accent`() =
        assertRing(AppTheme.WHITE, gap = true) { PlayerChoiceRow("Pick", selected = true, onClick = {}, modifier = it) }

    @Test
    fun `a primary dialog button shows focus on a pale accent`() =
        assertRing(AppTheme.WHITE, gap = true) { DialogButton("Go", onClick = {}, isPrimary = true, modifier = it) }

    @Test
    fun `a primary collection button shows focus on a pale accent`() =
        assertRing(AppTheme.WHITE, gap = true) {
            Box(it) { TmdbActionButton(onClick = {}, primary = true) { Text("Add") } }
        }

    @Test
    fun `a selected white subtitle colour shows focus`() {
        val chip = FocusRequester()
        assertRing(AppTheme.WHITE, gap = true) {
            Box(it) {
                ColorChip(Color.White, "Color 1 of 8", isSelected = true, enabled = true, focusRequester = chip, onClick = {})
            }
        }
    }
}

private val PAD = 24.dp
private val PAGE = Color(0xFF101010)
