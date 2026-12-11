package com.fetch.tv.ui.screens.detail

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.withFrameNanos
import com.fetch.tv.core.util.runSuspendCatching

suspend fun FocusRequester.requestFocusAfterFrames(frames: Int = 2): Boolean {
    repeat(frames.coerceAtLeast(0)) {
        withFrameNanos { }
    }
    repeat(4) { attempt ->
        val requested = runSuspendCatching { requestFocus() }.getOrDefault(false)
        if (requested) return true
        if (attempt < 3) {
            withFrameNanos { }
        }
    }
    return false
}
