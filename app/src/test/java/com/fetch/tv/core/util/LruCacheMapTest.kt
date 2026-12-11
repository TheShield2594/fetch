package com.fetch.tv.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LruCacheMapTest {
    @Test
    fun `keeps at most maxSize entries, dropping the least recently used`() {
        val cache = lruCacheMap<String, Int>(2)
        cache["a"] = 1
        cache["b"] = 2
        cache["a"] // a is now the most recently used
        cache["c"] = 3

        assertEquals(2, cache.size)
        assertNull(cache["b"])
        assertEquals(1, cache["a"])
        assertEquals(3, cache["c"])
    }
}
