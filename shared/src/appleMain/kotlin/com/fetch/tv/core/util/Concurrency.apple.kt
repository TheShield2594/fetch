package com.fetch.tv.core.util

import platform.Foundation.NSRecursiveLock

actual class SyncLock actual constructor() {
    private val lock = NSRecursiveLock()

    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

actual class ConcurrentMap<K : Any, V : Any> actual constructor() {
    private val lock = SyncLock()
    private val map = LinkedHashMap<K, V>()

    actual operator fun get(key: K): V? = lock.withLock { map[key] }
    actual operator fun set(key: K, value: V) {
        lock.withLock { map[key] = value }
    }
    actual fun remove(key: K): V? = lock.withLock { map.remove(key) }
    actual fun remove(key: K, value: V): Boolean = lock.withLock {
        if (map[key] == value) {
            map.remove(key)
            true
        } else {
            false
        }
    }
    actual fun putIfAbsent(key: K, value: V): V? = lock.withLock {
        map[key] ?: run {
            map[key] = value
            null
        }
    }

    /** Over a snapshot, so [action] may change the map, as with the JVM's weakly consistent view. */
    actual fun forEach(action: (K, V) -> Unit) {
        lock.withLock { map.entries.map { it.key to it.value } }.forEach { (key, value) -> action(key, value) }
    }
}
