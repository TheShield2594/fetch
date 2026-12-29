package com.fetch.tv.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.fetch.tv.domain.model.StreamBadge
import com.fetch.tv.ui.theme.FetchTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class StreamBadgeChipsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun rowHeight(focused: Boolean) = run {
        val badges = List(8) { StreamBadge(name = "Badge $it", imageURL = "file:///badge$it.png") }
        compose.setContent {
            FetchTheme(reduceMotion = true) {
                StreamBadgeChips(
                    badges = badges,
                    modifier = Modifier.width(100.dp).testTag("badges"),
                    fileSizeBytes = 4L shl 30,
                    showFileSizeBadge = true,
                    focused = focused
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("badges").getUnclippedBoundsInRoot().height
    }

    @Test
    fun `with reduced motion the focused row wraps so every badge shows`() {
        val height = rowHeight(focused = true)
        assertTrue("$height", height >= 40.dp)
    }

    @Test
    fun `an unfocused row stays on one line`() {
        assertEquals(20f, rowHeight(focused = false).value, 0.5f)
    }
}
