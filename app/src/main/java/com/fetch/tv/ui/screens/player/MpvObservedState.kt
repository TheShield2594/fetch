package com.fetch.tv.ui.screens.player

import java.util.concurrent.ConcurrentHashMap

/** mpv properties that change on events, observed rather than read every progress tick (#910). */
internal const val MPV_PAUSE_PROPERTY = "pause"
internal const val MPV_PAUSED_FOR_CACHE_PROPERTY = "paused-for-cache"
internal const val MPV_CORE_IDLE_PROPERTY = "core-idle"
internal const val MPV_EOF_REACHED_PROPERTY = "eof-reached"
internal const val MPV_SEEKABLE_PROPERTY = "seekable"
internal const val MPV_DURATION_PROPERTY = "duration"

internal val MPV_OBSERVED_FLAG_PROPERTIES = listOf(
    MPV_PAUSE_PROPERTY,
    MPV_PAUSED_FOR_CACHE_PROPERTY,
    MPV_CORE_IDLE_PROPERTY,
    MPV_EOF_REACHED_PROPERTY,
    MPV_SEEKABLE_PROPERTY,
)
internal val MPV_OBSERVED_DOUBLE_PROPERTIES = listOf(MPV_DURATION_PROPERTY)

/**
 * The latest value mpv pushed for each observed property.
 *
 * The progress tick used to read these over JNI on the main thread twice a
 * second, for as long as the player was open (the tick runs while paused since
 * #792), though they only change on events. mpv now pushes each change from its
 * event thread, and the tick reads the last one without crossing into native
 * code.
 *
 * Three states per property:
 * - reported: the value mpv last sent;
 * - reported unavailable (mpv sends no value, as for `duration` with no file
 *   loaded): null, as a direct read would answer then;
 * - never reported (before the observer's first event, or after [clear]): the
 *   caller's direct read, so nothing depends on the first event's timing.
 *
 * Written from mpv's event thread and read from the main thread. Each property
 * is one map entry, so a reader sees either the old value or the new one.
 */
internal class MpvObservedState {

    private sealed interface Slot {
        data class Flag(val value: Boolean) : Slot
        data class Number(val value: Double) : Slot
        data object Unavailable : Slot
    }

    private val slots = ConcurrentHashMap<String, Slot>()

    fun onFlag(property: String, value: Boolean) {
        slots[property] = Slot.Flag(value)
    }

    fun onDouble(property: String, value: Double) {
        slots[property] = Slot.Number(value)
    }

    fun onUnavailable(property: String) {
        if (property in MPV_OBSERVED_FLAG_PROPERTIES || property in MPV_OBSERVED_DOUBLE_PROPERTIES) {
            slots[property] = Slot.Unavailable
        }
    }

    /** Forget everything, so reads go back to mpv until it reports again (a released player). */
    fun clear() {
        slots.clear()
    }

    fun flag(property: String, read: () -> Boolean?): Boolean? = when (val slot = slots[property]) {
        is Slot.Flag -> slot.value
        Slot.Unavailable -> null
        is Slot.Number -> null
        null -> read()
    }

    fun double(property: String, read: () -> Double?): Double? = when (val slot = slots[property]) {
        is Slot.Number -> slot.value
        Slot.Unavailable -> null
        is Slot.Flag -> null
        null -> read()
    }
}
