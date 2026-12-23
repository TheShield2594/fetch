package com.fetch.desktop.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every control shows where the keyboard is. Reads the source, as a control without a ring looks
 * right until someone presses Tab: each clickable must be [fetchClickable], draw its own ring (or
 * light up some other way) from the same interaction source, or not take focus at all.
 */
class FocusRingSourceTest {
    @Test
    fun `every clickable shows keyboard focus`() {
        val files = File("src/main/kotlin/com/fetch/desktop/ui").walk().filter { it.extension == "kt" && it.name != "Focus.kt" }.toList()
        assertEquals(true, files.size > 50)
        assertEquals(emptyList<String>(), files.sortedBy { it.name }.flatMap { file -> offenders(file.readText()).map { "${file.name}:$it" } })
    }

    @Test
    fun `finds what it is looking for`() {
        assertEquals(listOf(2), offenders("fun a() {\n  Modifier.clickable(onClick = b)\n}"))
        assertEquals(listOf(2), offenders("fun a() {\n  Modifier.clickable { b() }\n}"))
        assertEquals(listOf(2), offenders("fun a() {\n  Modifier.clickable(interactionSource = i, indication = null) {}\n}\nfun b() {\n  Modifier.fetchFocusRing(i)\n}"))
        assertEquals(emptyList<Int>(), offenders("fun a() {\n  Modifier.fetchFocusRing(i, s).clickable(interactionSource = i, indication = null) {}\n}"))
        assertEquals(emptyList<Int>(), offenders("fun a() {\n  Modifier.focusProperties { canFocus = false }\n    .clickable { b() }\n}"))
        assertEquals(listOf(2), offenders("fun a() {\n  DropdownMenuItem(text = {}, onClick = b)\n}"))
        // A card that puts the ring on its picture has to do so.
        assertEquals(listOf(2), offenders("fun a() {\n  Modifier.fetchClickable(i, shape = null, onClick = b)\n}"))
        assertEquals(listOf(2), offenders("fun a() {\n  Modifier.fetchClickable(\n    i,\n    shape = null,\n    onClick = b,\n  )\n}"))
        assertEquals(emptyList<Int>(), offenders("fun a() {\n  Modifier.fetchClickable(\n    interaction = i,\n    shape = null,\n    onClick = b,\n  )\n  Modifier.fetchFocusRing(i, s)\n}"))
        assertEquals(emptyList<Int>(), offenders("fun a() {\n  Modifier.fetchClickable(i, shape = null) { b() }\n  Modifier.fetchFocusRing(i, s)\n}"))
        assertEquals(emptyList<Int>(), offenders("fun a() {\n  Modifier.fetchClickable(i, s) { b() }\n}"))
    }

    /** The lines of [source] with a control that hides the focus. */
    private fun offenders(source: String): List<Int> {
        val functions = Regex("""(?m)^(?:\w+ )*fun """).findAll(source).map { it.range.first }.toList()
        return Regex("""\.(?:combinedClickable|clickable|toggleable|selectable)\b|(?<!fun )\bDropdownMenuItem\(|\.fetchClickable\([^)]*shape = null""").findAll(source).filter { control ->
            val at = control.range.first
            if (source.substring(0, at).substringAfterLast('\n').startsWith("import ")) return@filter false
            val function = source.substring(functions.lastOrNull { it <= at } ?: 0, functions.firstOrNull { it > at } ?: source.length)
            val before = source.substring(0, at).lines().takeLast(3).joinToString("\n")
            val interaction = Regex("""(?:interactionSource = |^\.fetchClickable\(\s*(?:interaction = )?)(\w+)""").find(source.substring(at, minOf(source.length, at + 300)).substringBefore("\n\n"))?.groupValues?.get(1)
            val shown = interaction != null && interaction != "remember" &&
                Regex("""fetchFocusRing\($interaction\b|\b$interaction\.collectIsFocusedAsState""").containsMatchIn(function)
            !shown && "canFocus = false" !in before
        }.map { source.substring(0, it.range.first).count { c -> c == '\n' } + 1 }.toList()
    }
}
