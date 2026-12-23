package com.fetch.desktop.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Locale
import java.util.concurrent.CompletableFuture
import javax.accessibility.Accessible
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.accessibility.AccessibleState
import javax.accessibility.AccessibleStateSet

class ScreenReaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the desktop decides unless told otherwise`() {
        assertTrue(ScreenReader.wanted(null) { true })
        assertFalse(ScreenReader.wanted(null) { false })
        assertFalse(ScreenReader.wanted("0") { true })
        assertTrue(ScreenReader.wanted("1") { false })
        assertTrue(ScreenReader.wanted("maybe") { true })
    }

    @Test
    fun `the library comes with the package`() {
        assertNull(ScreenReader.library(null))
        assertNull(ScreenReader.library(folder.root.path))
        // Where the packaged app finds it, and the class it loads.
        assertTrue(ScreenReader.library("resources/linux-x64")!!.length() > 0)
        val wrapper = Class.forName("org.GNOME.Accessibility.AtkWrapper", false, javaClass.classLoader)
        wrapper.getMethod("dispatchFocusEvent", Any::class.java)
        wrapper.getMethod("getInstance", AccessibleContext::class.java)
        wrapper.getMethod("announce", AccessibleContext::class.java, ByteArray::class.java)
    }

    @Test
    fun `no reader, no bridge`() {
        ScreenReader.connect(CompletableFuture.completedFuture(false))
        ScreenReader.connect(CompletableFuture<Boolean>().apply { completeExceptionally(IllegalStateException("bus")) })
        assertFalse(ScreenReader.connected)
        ScreenReader.announce("nobody to hear it")
        assertNull(System.getProperty("fetch.atk.library"))
    }

    @Test
    fun `focus is announced once, and again after coming back`() {
        val play = Node("Play", focused = true)
        val back = Node("Back")
        val window = Node("window", focused = true, children = listOf(play, back))
        val said = mutableListOf<String>()
        val announcer = FocusAnnouncer({ FocusAnnouncer.focused(it) { c -> c.accessibleName != "window" } }) { said += it.accessibleName }

        announcer.look(window)
        announcer.look(window)
        assertEquals(listOf("Play"), said)
        play.focused = false
        back.focused = true
        announcer.look(window)
        assertEquals(listOf("Play", "Back"), said)
        announcer.look(null)
        announcer.look(window)
        assertEquals(listOf("Play", "Back", "Back"), said)
    }

    @Test
    fun `the topmost layer wins, and one failure doesn't silence the rest`() {
        val page = Node("page", children = listOf(Node("Play", focused = true)))
        val ok = Node("OK", focused = true)
        val window = Node("window", children = listOf(page, Node("dialog", children = listOf(ok))))
        val said = mutableListOf<String>()
        val announcer = FocusAnnouncer({ FocusAnnouncer.focused(it) { true } }) {
            said += it.accessibleName
            if (it.accessibleName == "OK") error("bridge")
        }
        announcer.look(window)
        ok.focused = false
        announcer.look(window)
        assertEquals(listOf("OK", "Play"), said)
    }

    private class Node(private val name: String, var focused: Boolean = false, private val children: List<Node> = emptyList()) :
        AccessibleContext(), Accessible {
        override fun getAccessibleContext(): AccessibleContext = this
        override fun getAccessibleName() = name
        override fun getAccessibleRole(): AccessibleRole = AccessibleRole.PUSH_BUTTON
        override fun getAccessibleStateSet() = AccessibleStateSet().apply { if (focused) add(AccessibleState.FOCUSED) }
        override fun getAccessibleIndexInParent() = 0
        override fun getAccessibleChildrenCount() = children.size
        override fun getAccessibleChild(i: Int): Accessible = children[i]
        override fun getLocale(): Locale = Locale.ROOT
    }
}
