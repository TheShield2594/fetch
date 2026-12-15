package com.fetch.tv.core.profile

/**
 * The wait after too many wrong PINs, in words ("30 seconds", "2 minutes"), for clients without
 * Android's plural resources. Under a minute in seconds; otherwise whole minutes, rounded up so
 * the wait is never shorter than it says. The TV's own copy is `pinWaitInWords`, from resources.
 */
object PinWait {
    fun inWords(retryAfterSeconds: Int): String {
        val seconds = retryAfterSeconds.coerceAtLeast(1)
        if (seconds < 60) return if (seconds == 1) "1 second" else "$seconds seconds"
        val minutes = (seconds + 59) / 60
        return if (minutes == 1) "a minute" else "$minutes minutes"
    }
}
