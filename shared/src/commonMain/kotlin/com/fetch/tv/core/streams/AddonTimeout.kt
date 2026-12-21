package com.fetch.tv.core.streams

import kotlinx.serialization.Serializable

/**
 * How long an addon's sources may take before it is given up on: the Android TV's
 * `AddonTimeoutPreferences` (Settings › Advanced › Addon timeout and "Don't wait for slow
 * addons"), kept on the device.
 */
@Serializable
data class AddonTimeout(
    val timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
    /** "Don't wait for slow addons": [FAST_TIMEOUT_SECONDS], whatever [timeoutSeconds] says. */
    val skipSlowAddons: Boolean = false
) {
    /** The budget each addon request gets now. */
    val effectiveTimeoutMs: Long get() = (if (skipSlowAddons) FAST_TIMEOUT_SECONDS else normalized(timeoutSeconds)) * 1_000L

    /** [seconds] if offered, else the default, as the Android TV stores it. */
    fun withTimeoutSeconds(seconds: Int): AddonTimeout = copy(timeoutSeconds = normalized(seconds))

    companion object {
        const val DEFAULT_TIMEOUT_SECONDS = 25
        const val FAST_TIMEOUT_SECONDS = 8
        val TIMEOUT_OPTIONS_SECONDS: List<Int> = listOf(10, 15, 25, 40, 60)

        fun normalized(seconds: Int): Int = seconds.takeIf { it in TIMEOUT_OPTIONS_SECONDS } ?: DEFAULT_TIMEOUT_SECONDS
    }
}
