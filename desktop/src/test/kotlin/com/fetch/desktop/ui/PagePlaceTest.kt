package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** Going back to a page lands on the card that was open, and the arrows move over any page (#1752). */
@OptIn(ExperimentalTestApi::class)
class PagePlaceTest {
    private class App {
        val home = PagePlace()
        var place by mutableStateOf(home)
        /** How many cards a row has: none until it has loaded. */
        var cards by mutableStateOf(30)
        val rail = FocusRequester()

        fun open() { place = PagePlace() }
        fun back() {
            home.comeBack()
            place = home
        }
    }

    /** A rail beside a page of ten rows; each card opens another page. */
    private fun app(test: ComposeUiTest.(App) -> Unit) = runComposeUiTest {
        val app = App()
        KeyboardFocus.visible = true
        setContent {
            val saved = rememberSaveableStateHolder()
            CompositionLocalProvider(LocalRailFocus provides app.rail) {
                Row(Modifier.width(900.dp).height(600.dp)) {
                    SecondaryButton("Rail", onClick = {}, modifier = Modifier.settlesPage(app.place).focusRequester(app.rail))
                    saved.SaveableStateProvider(app.place.id) {
                        PageHost(app.place) {
                            if (app.place !== app.home) SecondaryButton("Play", onClick = {})
                            else {
                                val list = rememberLazyListState()
                                ScrollbarBox(list, Modifier.fillMaxSize()) {
                                    LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        items(if (app.cards == 0) emptyList() else (0..9).toList(), key = { "row $it" }) { row ->
                                            Column {
                                                Text("Row $row")
                                                LazyRow(modifier = Modifier.arrowKeyRow(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    items((0 until app.cards).toList(), key = { it }) { card ->
                                                        Text("$row-$card", modifier = Modifier.fetchClickable(onClick = app::open).width(120.dp).height(90.dp))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        test(app)
    }

    private fun ComposeUiTest.press(key: Key, times: Int = 1) = repeat(times) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.focused(): String =
        onAllNodes(isFocused() and hasClickAction()).fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()

    /** To the seventh row, twelve along: both scrolled away from where they start. */
    private fun ComposeUiTest.goDeep(app: App): String {
        runOnIdle { app.place.enter() }
        waitForIdle()
        assertEquals("0-0", focused())
        press(Key.DirectionDown, 6)
        press(Key.DirectionRight, 12)
        return focused().also { assertEquals("6-12", it) }
    }

    @Test
    fun `back lands on the card that was opened, scrolled as it was`() = app {
        val card = goDeep(it)
        press(Key.Enter)
        assertEquals("another page", "", focused())
        runOnIdle { it.back() }
        waitForIdle()
        assertEquals(card, focused())
    }

    @Test
    fun `back waits for a page that loads again`() = app {
        val card = goDeep(it)
        press(Key.Enter)
        runOnIdle {
            it.cards = 0
            it.back()
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals("", focused())
        runOnIdle { it.cards = 30 }
        waitForIdle()
        assertEquals(card, focused())
    }

    @Test
    fun `a card that loads late doesn't take the keyboard from the rail`() = app {
        goDeep(it)
        press(Key.Enter)
        runOnIdle {
            it.cards = 0
            it.back()
        }
        mainClock.advanceTimeBy(500)
        runOnIdle { it.rail.requestFocus() }
        runOnIdle { it.cards = 30 }
        waitForIdle()
        mainClock.advanceTimeBy(6_000)
        waitForIdle()
        assertEquals("Rail", focused())
    }

    @Test
    fun `what a page keeps lasts as long as its place`() {
        val place = PagePlace()
        val filter = place.keep("filter") { mutableStateOf("all") }
        filter.value = "films"
        assertEquals("films", place.keep("filter") { mutableStateOf("all") }.value)
        assertEquals("all", PagePlace().keep("filter") { mutableStateOf("all") }.value)
    }

    @Test
    fun `a card that is gone leaves the keyboard on the page`() = app {
        goDeep(it)
        press(Key.Enter)
        runOnIdle {
            it.cards = 5
            it.back()
        }
        mainClock.advanceTimeBy(6_000)
        waitForIdle()
        assertEquals("on some card, not nowhere: ${focused()}", true, Regex("[0-9]-[0-4]").matches(focused()))
    }

    @Test
    fun `a card of another page isn't taken for it`() = app {
        goDeep(it)
        press(Key.Enter)
        runOnIdle { it.place.enter() }
        waitForIdle()
        assertEquals("Play", focused())
    }

    @Test
    fun `Left from the edge goes to the rail, and the other edges hold`() = app {
        runOnIdle { it.place.enter() }
        waitForIdle()
        press(Key.DirectionUp)
        assertEquals("0-0", focused())
        press(Key.DirectionRight, 35)
        assertEquals("0-29", focused())
        press(Key.DirectionLeft, 29)
        assertEquals("0-0", focused())
        press(Key.DirectionLeft)
        assertEquals("Rail", focused())
    }
}
