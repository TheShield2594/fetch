package com.fetch.tv.ui.screens.settings

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Keeps the TV Settings look agreed in #897 from drifting back: outcomes are said inline with
 * [SettingsInlineMessage] rather than in toasts, and every row drawn with [settingsRowColors] takes
 * the shared focus scale ([settingsRowScale]) instead of a hard-coded `focusedScale = 1f`.
 */
class SettingsLookGuardTest {

    private val settingsDir = File("src/main/java/com/fetch/tv/ui/screens/settings")

    private fun sources(): Map<String, String> {
        check(settingsDir.isDirectory) { "Run from the app module; ${settingsDir.absolutePath} is missing" }
        return settingsDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.name to it.readText() }
    }

    @Test
    fun `settings pages report outcomes inline, not in toasts`() {
        val toast = Regex("""\bToast\.makeText\b|^import android\.widget\.Toast\b""", RegexOption.MULTILINE)
        val offenders = sources().filterValues { toast.containsMatchIn(it) }.keys.sorted()
        assertTrue("Use SettingsInlineMessage instead of a Toast in: $offenders", offenders.isEmpty())
    }

    @Test
    fun `rows with the row colours use the shared focus scale`() {
        val rowCard = Regex("""colors = settingsRowColors\(\),(?:\n[^\n]*){0,3}?\n\s*scale = ([^\n]+)""")
        val offenders = sources().flatMap { (name, text) ->
            rowCard.findAll(text)
                .filter { it.groupValues[1].trim() != "settingsRowScale()" }
                .map { "$name: ${it.groupValues[1].trim()}" }
                .toList()
        }
        assertTrue("Rows must use settingsRowScale(): $offenders", offenders.isEmpty())
        val rows = sources().values.sumOf { rowCard.findAll(it).count() }
        assertTrue("Expected the row cards to be found; the pattern may be stale", rows >= 4)
    }
}
