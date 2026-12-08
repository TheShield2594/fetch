package com.fetch.tv.ui.screens.home

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Orders a Continue Watching window change against older-seed publication. A pass reads the
 * generation when it starts; [bump] (a window or profile change) and [publishIfCurrent] share one
 * lock, so a pass can't check the generation, lose the race to a bump, and still publish cards
 * judged against the old cutoff after the new window has published. Snapshot saves are ordered the
 * same way by [persistIfCurrent].
 */
internal class OlderSeedPublishGate {
    val generation = AtomicInteger(0)
    private val lock = Any()
    private val persistMutex = Mutex()

    /** Invalidates every pass started before this call; returns once no stale publish is running. */
    fun bump(): Int = synchronized(lock) { generation.incrementAndGet() }

    /**
     * Runs [publish] only while [expected] is still the current generation (always when null),
     * holding off any [bump] until it returns. [publish] must not suspend.
     */
    fun publishIfCurrent(expected: Int?, publish: () -> Unit): Boolean = synchronized(lock) {
        if (expected != null && generation.get() != expected) return false
        publish()
        true
    }

    /**
     * Runs the snapshot save [persist] one at a time with every other Continue Watching snapshot
     * save, and only while [expected] is still current (always when null). The check happens
     * inside the lock, so a stale pass either finishes its write before a newer save starts or
     * doesn't write at all: it can't overwrite the snapshot of a window it predates.
     */
    suspend fun persistIfCurrent(expected: Int?, persist: suspend () -> Unit): Boolean =
        persistMutex.withLock {
            if (expected != null && generation.get() != expected) return@withLock false
            persist()
            true
        }
}
