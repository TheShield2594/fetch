package com.fetch.tv.core.util

import java.util.Collections

/**
 * A thread-safe map that keeps at most [maxSize] entries, dropping the least recently used.
 * For in-memory caches on low-memory TVs, where an unbounded map grows for as long as the
 * app runs. Iterating it (`entries`, `keys`, `values`) must hold `synchronized(map)`, as with
 * any [Collections.synchronizedMap].
 */
fun <K, V> lruCacheMap(maxSize: Int): MutableMap<K, V> {
    require(maxSize > 0) { "maxSize must be positive" }
    val lru = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxSize
    }
    return Collections.synchronizedMap(lru)
}
