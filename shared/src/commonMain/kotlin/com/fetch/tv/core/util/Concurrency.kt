package com.fetch.tv.core.util

/** A lock that the thread holding it may take again, like a JVM monitor. */
expect class SyncLock() {
    fun <T> withLock(block: () -> T): T
}

/**
 * A map safe to use from several threads at once. On the JVM it is a `ConcurrentHashMap`, so
 * [forEach] sees a weakly consistent view and never throws on a change made while it runs.
 */
expect class ConcurrentMap<K : Any, V : Any>() {
    operator fun get(key: K): V?
    operator fun set(key: K, value: V)
    fun remove(key: K): V?

    /** Removes [key] only while it still maps to [value]; true when it did. */
    fun remove(key: K, value: V): Boolean

    /** Puts [value] unless [key] has one; returns the value [key] already had, else null. */
    fun putIfAbsent(key: K, value: V): V?
    fun forEach(action: (K, V) -> Unit)
}
