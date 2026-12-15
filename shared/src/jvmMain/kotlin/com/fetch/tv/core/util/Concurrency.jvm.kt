package com.fetch.tv.core.util

import java.util.concurrent.ConcurrentHashMap

actual class SyncLock actual constructor() {
    actual fun <T> withLock(block: () -> T): T = synchronized(this, block)
}

actual class ConcurrentMap<K : Any, V : Any> actual constructor() {
    private val map = ConcurrentHashMap<K, V>()

    actual operator fun get(key: K): V? = map[key]
    actual operator fun set(key: K, value: V) {
        map[key] = value
    }
    actual fun remove(key: K): V? = map.remove(key)
    actual fun remove(key: K, value: V): Boolean = map.remove(key, value)
    actual fun putIfAbsent(key: K, value: V): V? = map.putIfAbsent(key, value)
    actual fun forEach(action: (K, V) -> Unit) {
        for ((key, value) in map) action(key, value)
    }
}
