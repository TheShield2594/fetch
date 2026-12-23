package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.fetch.desktop.player.SubtitleStyle
import com.fetch.tv.domain.model.PROFILE_AVATAR_COLORS
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** What a screen reader is told about the shared controls (#1749): name, kind and state. */
@OptIn(ExperimentalTestApi::class)
class AccessibleControlsTest {
    private fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
    private val choices = listOf(DropdownOption("a", "First"), DropdownOption("b", "Second"))

    private fun ComposeUiTest.roles(role: Role) = onAllNodes(role(role)).fetchSemanticsNodes().size

    @Test
    fun `a toggle row is one switch that says whether it is on`() = runComposeUiTest {
        var on by mutableStateOf(false)
        setContent { FetchTheme { SettingsToggle("Autoplay", "Plays the next one.", on) { on = it } } }
        onNode(hasText("Autoplay") and role(Role.Switch)).assertIsOff().performClick()
        onNode(hasText("Autoplay") and role(Role.Switch)).assertIsOn()
        assertEquals(1, onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)).fetchSemanticsNodes().size)
    }

    @Test
    fun `a row that picks a value reads its title and value`() = runComposeUiTest {
        var picked by mutableStateOf("a")
        setContent {
            FetchTheme {
                Column {
                    SettingsChoice("Quality", "How sharp.", picked, choices, onSelect = { picked = it })
                    SettingsStepper("Size", null, picked, choices) { picked = it }
                }
            }
        }
        onNode(hasContentDescription("Quality, First, How sharp.") and role(Role.Button)).assertExists()
        onNode(hasContentDescription("More, Size")).performClick()
        onNode(hasContentDescription("Size, Second") and role(Role.Button)).assertExists()
        onNode(hasContentDescription("Quality, Second, How sharp.")).assertExists()
    }

    @Test
    fun `a text field has the name of its setting`() = runComposeUiTest {
        setContent {
            FetchTheme {
                Column {
                    SettingsRow("API key") { InputField("", {}, "Not set") }
                    InputField("", {}, "Title")
                }
            }
        }
        onNode(hasSetTextAction() and hasContentDescription("API key")).assertExists()
        onNode(hasSetTextAction() and hasContentDescription("Title")).assertExists()
    }

    @Test
    fun `the PIN field is named by its question`() = runComposeUiTest {
        setContent { FetchTheme { PinDialog("Enter the PIN for Sam", null, null, onDismiss = {}, onSubmit = {}) } }
        onNode(hasSetTextAction() and hasContentDescription("Enter the PIN for Sam")).assertExists()
    }

    @Test
    fun `the sidebar's entries are tabs, one of them selected`() = runComposeUiTest {
        setContent {
            FetchTheme { Sidebar(listOf(SidebarItem("Home", FetchIcons.Home, true) {}, SidebarItem("Search", FetchIcons.Search, false) {}), profile = null, onProfile = {}) }
        }
        assertEquals(2, roles(Role.Tab))
        onNode(role(Role.Tab) and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)).assert(hasText("Home") or hasContentDescription("Home")).assertIsSelected()
    }

    @Test
    fun `a change is said, what was there already is not`() = runComposeUiTest {
        val said = mutableListOf<String>()
        var text by mutableStateOf<String?>("Low")
        var on by mutableStateOf(true)
        setContent { AnnounceChanges(text, enabled = on, say = said::add) }
        waitForIdle()
        text = "High"
        waitForIdle()
        text = null
        waitForIdle()
        on = false
        text = "Off screen"
        waitForIdle()
        assertEquals(listOf("High"), said)
    }

    @Test
    fun `a tab says once that it is selected, when it gets the focus or is picked`() = runComposeUiTest {
        val said = mutableListOf<String>()
        var picked by mutableStateOf(0)
        setContent {
            Column {
                repeat(2) { i -> Box(Modifier.testTag("tab$i").size(40.dp).choice(picked == i, Role.Tab, said::add).fetchClickable { picked = i }) }
            }
        }
        onNodeWithTag("tab0").requestFocus()
        waitForIdle()
        assertEquals(listOf("Selected"), said)
        onNodeWithTag("tab1").requestFocus()
        waitForIdle()
        assertEquals("not selected yet", 1, said.size)
        onNodeWithTag("tab1").performClick()
        waitForIdle()
        assertEquals(listOf("Selected", "Selected"), said)
    }

    @Test
    fun `colours side by side have different names`() {
        listOf(
            listOf("#FF6B6B", "#FFB37A", "#FFD45C", "#22D37C", "#4DE3FF", "#3185F5", "#B75AFF", "#EC70A9", "#FFFFFF"),
            SubtitleStyle.TextPresets,
            SubtitleStyle.OutlinePresets
        ).forEach { colors ->
            val names = colors.map(ColorNames::of)
            assertEquals("$colors are $names", names.size, names.toSet().size)
            assertEquals(emptyList<String>(), names.filter { it.startsWith("#") })
        }
        assertEquals(PROFILE_AVATAR_COLORS.size, ColorNames.profileNames.size)
        assertEquals("Crimson", ColorNames.ofProfile(PROFILE_AVATAR_COLORS.first()))
    }
}

/**
 * Reads the source, as a control with no role or name looks right to anyone who can see it: each
 * plain clickable says what kind of control it is, and each text field and slider has a name.
 */
class AccessibleControlsSourceTest {
    private val sources = File("src/main/kotlin/com/fetch/desktop/ui").walk().filter { it.extension == "kt" }.sortedBy { it.name }.toList()

    private fun offenders(control: Regex, wanted: Regex, reach: Int): List<String> = sources.flatMap { file ->
        val lines = file.readLines()
        lines.indices.filter { i ->
            control.containsMatchIn(lines[i]) && !lines[i].startsWith("import ") && "canFocus = false" !in lines.subList(maxOf(0, i - 1), i + 1).joinToString("\n") &&
                !wanted.containsMatchIn(lines.subList(i, minOf(lines.size, i + reach)).joinToString("\n"))
        }.map { "${file.name}:${it + 1}" }
    }

    @Test
    fun `every clickable has a role`() {
        assertEquals(emptyList<String>(), offenders(Regex("""\.(?:combinedClickable|clickable)\b"""), Regex("""role = """), 6))
    }

    @Test
    fun `every text field and slider has a name`() {
        assertEquals(emptyList<String>(), offenders(Regex("""(?<![\w.])(?:BasicTextField|OutlinedTextField|TextField|Slider)\("""), Regex("""named\("""), 30))
    }
}
