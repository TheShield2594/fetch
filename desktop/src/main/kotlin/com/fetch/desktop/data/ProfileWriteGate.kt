package com.fetch.desktop.data

import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps writes into an open profile's folder from recreating it after the profile was deleted
 * or replaced on the Fetch website (#1535). Writes go through [run] (or, for the progress
 * writer, [queuePending] and [drainPending]); [closeAndDrain] stops new ones and waits for one
 * in progress before the caller deletes the folder.
 */
class ProfileWriteGate<T> {
    @Volatile private var profileRemoved = false
    private val writeLock = Any()
    private val progressLock = Any()
    private val pending = AtomicReference<T?>(null)

    val removed: Boolean get() = profileRemoved

    /** Runs [write] unless the profile is gone; returns null when it wasn't run. */
    fun <R> run(write: () -> R): R? = synchronized(writeLock) {
        if (profileRemoved) null else write()
    }

    /**
     * Keeps [value] to be written soon, starting [start] when none was waiting. False (and no
     * start) when the profile is gone.
     */
    fun queuePending(value: T, start: () -> Unit): Boolean = synchronized(writeLock) {
        if (profileRemoved) return false
        if (pending.getAndSet(value) == null) start()
        true
    }

    /** Writes the newest pending value, one write at a time and in order (also on shutdown). */
    fun drainPending(write: (T) -> Unit): Unit = synchronized(progressLock) {
        val value = pending.getAndSet(null) ?: return
        if (profileRemoved) return
        write(value)
    }

    /**
     * Marks the profile gone, then waits for a progress write in progress and drops any waiting
     * one. The folder can be deleted once this returns.
     */
    fun closeAndDrain(): Unit = synchronized(writeLock) {
        profileRemoved = true
        synchronized(progressLock) { pending.set(null) }
    }
}
