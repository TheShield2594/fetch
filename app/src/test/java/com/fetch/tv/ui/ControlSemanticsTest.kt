package com.fetch.tv.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.screens.detail.PlayButton
import com.fetch.tv.ui.screens.detail.SeasonTabs
import com.fetch.tv.ui.screens.livetv.GuideCell
import com.fetch.tv.ui.screens.settings.ColorSelectionDialog
import com.fetch.tv.ui.screens.settings.SettingsMultiChoiceDialog
import com.fetch.tv.ui.screens.settings.SettingsPickerOption
import com.fetch.tv.ui.screens.settings.SettingsSingleChoiceDialog
import com.fetch.tv.ui.theme.FetchTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** What TalkBack gets from controls whose state or second action only showed on screen (#1743, #1747). */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class ControlSemanticsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun string(id: Int, vararg args: Any) = compose.activity.getString(id, *args)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { FetchTheme { content() } }
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.assertRole(role: Role) =
        assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, role))

    /** TalkBack's double tap. */
    private fun SemanticsNodeInteraction.activate() = performSemanticsAction(SemanticsActions.OnClick)

    private fun SemanticsNodeInteraction.longClickLabel() =
        fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick)?.label

    private val options = listOf(SettingsPickerOption("a", "Alpha"), SettingsPickerOption("b", "Beta"))

    @Test
    fun `a single-choice row is a radio button that says whether it is selected`() {
        show { SettingsSingleChoiceDialog("Pick", options, "b", onOptionSelected = {}, onDismiss = {}) }
        compose.onNodeWithText("Alpha").assertRole(Role.RadioButton).assertIsNotSelected()
        compose.onNodeWithText("Beta").assertRole(Role.RadioButton).assertIsSelected()
    }

    @Test
    fun `a multi-choice row is a checkbox that follows its choice`() {
        show { SettingsMultiChoiceDialog("Pick", options, listOf("b"), onValuesSelected = {}, onDismiss = {}) }
        compose.onNodeWithText("Beta").assertRole(Role.Checkbox).assertIsOn()
        compose.onNodeWithText("Alpha").assertRole(Role.Checkbox).assertIsOff().activate()
        compose.onNodeWithText("Alpha").assertIsOn()
    }

    @Test
    fun `the colour dialog's opacity buttons are named and say the opacity`() {
        show {
            ColorSelectionDialog("Colour", listOf(Color.White, Color.Red), Color.White, onColorSelected = {}, onDismiss = {})
        }
        val opacity = string(R.string.sub_opacity)
        fun opacityReads(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)
        val decrease = compose.onNodeWithContentDescription(string(R.string.cd_decrease_setting, opacity))
        decrease.assert(opacityReads("100%"))
        decrease.activate()
        decrease.assert(opacityReads("90%"))
        compose.onNodeWithContentDescription(string(R.string.cd_increase_setting, opacity)).assert(opacityReads("90%"))
    }

    @Test
    fun `Play offers its options as a long click`() {
        var opened = 0
        show { PlayButton(text = "Play", onClick = {}, onLongPress = { opened++ }) }
        val play = compose.onNodeWithText("Play")
        assertEquals(string(R.string.cd_card_options), play.longClickLabel())
        play.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun `season tabs say which is selected and offer the season's actions`() {
        val held = mutableListOf<Int>()
        val selectedTab = FocusRequester()
        show {
            SeasonTabs(
                seasons = listOf(1, 2),
                selectedSeason = 2,
                onSeasonSelected = {},
                onSeasonLongPress = { held += it },
                selectedTabFocusRequester = selectedTab
            )
        }
        val tabs = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        tabs[0].assertIsNotSelected()
        tabs[1].assertIsSelected()
        assertEquals(string(R.string.episodes_season_actions), tabs[0].longClickLabel())
        tabs[0].performSemanticsAction(SemanticsActions.OnLongClick)
        compose.runOnIdle { assertEquals(listOf(1), held) }
    }

    @Test
    fun `a guide cell names its long click`() {
        var held = 0
        show {
            GuideCell(onClick = {}, onLongClick = { held++ }, onLongClickLabel = "Programme details", modifier = Modifier.size(200.dp)) {
                Text("News")
            }
        }
        val cell = compose.onNodeWithText("News")
        assertEquals("Programme details", cell.longClickLabel())
        cell.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.runOnIdle { assertEquals(1, held) }
    }
}
