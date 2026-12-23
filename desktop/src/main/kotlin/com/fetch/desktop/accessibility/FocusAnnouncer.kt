package com.fetch.desktop.accessibility

import java.awt.KeyboardFocusManager
import javax.accessibility.Accessible
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleState
import javax.swing.Timer

/**
 * Tells the screen reader bridge which control has the keyboard focus.
 *
 * Nothing else does on Linux: Compose only fires a change on the control itself, and the bridge
 * listens to a control only once the reader has asked about it, so Tab to a new one said nothing.
 * Compose has no public signal for focus over the whole window either (it also moves without a key,
 * as when a dialog opens), hence the look every [INTERVAL_MS]. Runs only while the bridge is loaded.
 */
internal class FocusAnnouncer(
    private val find: (AccessibleContext) -> AccessibleContext? = { focused(it) },
    private val announce: (AccessibleContext) -> Unit
) {
    private var last: AccessibleContext? = null

    fun start() {
        Timer(INTERVAL_MS) {
            // Leaving the window forgets the control, so coming back says where the focus is.
            look(KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow as? Accessible)
        }.start()
    }

    internal fun look(window: Accessible?) {
        val now = window?.accessibleContext?.let(find)
        if (now === last) return
        last = now
        // The bridge failing on one control must not stop the next one being announced.
        if (now != null) runCatching { announce(now) }
    }

    companion object {
        private const val INTERVAL_MS = 100

        /**
         * The focused control under [context]; in the topmost layer when a dialog covers another.
         * The window and its panes are focused too, so only what [isControl] accepts counts.
         */
        internal fun focused(
            context: AccessibleContext,
            isControl: (AccessibleContext) -> Boolean = { it.javaClass.name.startsWith("androidx.compose.") }
        ): AccessibleContext? {
            for (i in context.accessibleChildrenCount - 1 downTo 0) {
                val child = context.getAccessibleChild(i)?.accessibleContext ?: continue
                focused(child, isControl)?.let { return it }
            }
            return context.takeIf { isControl(it) && it.accessibleStateSet?.contains(AccessibleState.FOCUSED) == true }
        }
    }
}
