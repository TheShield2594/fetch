package com.fetch.tv.core.remote

import android.view.View
import java.lang.ref.WeakReference

/**
 * The windows phone-remote input goes to. A dialog is a window of its own, so key events sent to
 * the activity never reach a field in an open dialog: the dialog's view is registered here while it
 * shows, and the newest one gets the input. With none open, input goes to the activity.
 */
object RemoteKeyTargets {
    private val views = ArrayList<WeakReference<View>>()

    @Synchronized
    fun push(view: View) {
        views += WeakReference(view)
    }

    @Synchronized
    fun remove(view: View) {
        views.removeAll { it.get() == null || it.get() === view }
    }

    /** The newest registered window still attached, or null when only the activity is open. */
    @Synchronized
    fun current(): View? {
        views.removeAll { it.get() == null }
        return views.lastOrNull { it.get()?.isAttachedToWindow == true }?.get()
    }
}
