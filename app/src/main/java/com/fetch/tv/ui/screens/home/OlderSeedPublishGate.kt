package com.fetch.tv.ui.screens.home

import java.util.concurrent.atomic.AtomicInteger

/**
 * Orders a Continue Watching window change against older-seed publication. A pass reads the
 * generation when it starts; [bump] (a window or profile change) and [publishIfCurrent] share one
 * lock, so a pass can't check the generation, lose the race to a bump, and still publish cards
 * judged against the old cutoff after the new window has published.
 */
internal class OlderSeedPublishGate {
    val generation = AtomicInteger(0)
    private val lock = Any()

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
}
