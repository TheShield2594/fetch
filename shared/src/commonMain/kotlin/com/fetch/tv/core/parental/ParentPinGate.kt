package com.fetch.tv.core.parental

/**
 * The parent-PIN gate in front of what a restricted profile may not do on its own: opening
 * settings, managing addons, phone setup, or leaving the profile. The Android TV's rules
 * (`ParentalControls.guardPinProfileId`, `isGateUnlocked`, `ParentalGateViewModel`), kept
 * platform-free for the Apple TV:
 *
 * - The gate applies only when the open profile is restricted (a kids profile or one with an age
 *   limit) and the main (parent) profile has a PIN; otherwise everything is open, as there is
 *   no PIN a parent could have set.
 * - Entering the parent PIN unlocks the gate for the profile it was entered on, for
 *   [UNLOCK_WINDOW_MS]. While a guarded screen is open the unlock doesn't time out; when the
 *   last one closes the gate locks again.
 * - A one-off action (leaving the profile, signing out) doesn't keep the gate open: after it the
 *   gate locks unless a guarded screen is open.
 * - The gate locks whenever another profile opens, and when the app leaves the screen.
 *
 * Not thread-safe: the Apple TV calls it from the main thread.
 */
class ParentPinGate(private val now: () -> Long) {
    private var unlockedFor: Int? = null
    private var unlockedUntilMs = 0L
    private val openScreens = LinkedHashSet<String>()

    /** Goes up each time an unlocked gate locks again, so guarded screens on show ask again. */
    var locks: Int = 0
        private set

    /** Whether the parent PIN was entered on [profileSlot] lately (or a guarded screen holds it open). */
    fun isUnlocked(profileSlot: Int): Boolean =
        unlockedFor == profileSlot && (openScreens.isNotEmpty() || now() < unlockedUntilMs)

    /** True when an action on [profileSlot] needs the parent PIN right now. */
    fun needsPin(profileSlot: Int, profileRestricted: Boolean, parentHasPin: Boolean): Boolean =
        guarded(profileSlot, profileRestricted, parentHasPin) && !isUnlocked(profileSlot)

    /** The parent PIN was entered on [profileSlot]. */
    fun markUnlocked(profileSlot: Int) {
        unlockedFor = profileSlot
        unlockedUntilMs = now() + UNLOCK_WINDOW_MS
    }

    /**
     * A one-off action ran after the PIN: the gate locks again unless a guarded screen is
     * open, as the Android TV's gate does after it runs one.
     */
    fun finishedOneOff() {
        if (openScreens.isEmpty()) lock()
    }

    /** A guarded screen keyed [key] is on show: the unlock doesn't time out while it is. */
    fun openScreen(key: String) {
        openScreens += key
    }

    /** A guarded screen closed; with the last one gone the gate locks again. */
    fun closeScreen(key: String) {
        if (openScreens.remove(key) && openScreens.isEmpty()) lock()
    }

    fun lock() {
        val wasUnlocked = unlockedFor != null
        unlockedFor = null
        unlockedUntilMs = 0L
        if (wasUnlocked) locks++
    }

    companion object {
        const val UNLOCK_WINDOW_MS = 5 * 60_000L

        /**
         * Whether [profileSlot] is behind the gate at all: a restricted profile other than the
         * main one, when the main profile has a PIN.
         */
        fun guarded(profileSlot: Int, profileRestricted: Boolean, parentHasPin: Boolean): Boolean =
            profileSlot != MAIN_PROFILE_SLOT && profileRestricted && parentHasPin

        private const val MAIN_PROFILE_SLOT = 1
    }
}
