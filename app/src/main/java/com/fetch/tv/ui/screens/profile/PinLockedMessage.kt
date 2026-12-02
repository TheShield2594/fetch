package com.fetch.tv.ui.screens.profile

import android.content.res.Resources
import com.fetch.tv.R

/**
 * What a profile says after too many wrong PINs: kind, and the wait in words ("2 minutes") rather
 * than "Try again in 120s", which a child can't read and an adult has to work out.
 */
internal fun pinLockedMessage(resources: Resources, retryAfterSeconds: Int): String =
    resources.getString(R.string.profile_pin_locked_wait, pinWaitInWords(resources, retryAfterSeconds))

/** Under a minute in seconds; otherwise whole minutes, rounded up so the wait is never short. */
internal fun pinWaitInWords(resources: Resources, retryAfterSeconds: Int): String {
    val seconds = retryAfterSeconds.coerceAtLeast(1)
    if (seconds < 60) return resources.getQuantityString(R.plurals.profile_pin_locked_seconds, seconds, seconds)
    val minutes = (seconds + 59) / 60
    return resources.getQuantityString(R.plurals.profile_pin_locked_minutes, minutes, minutes)
}
