package com.fetch.tv.core.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #727: one subtitle file is downloaded once per player. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SubtitleBodyMemoTest {

    @Test
    fun `a second request reuses the finished body`() = runTest {
        val memo = SubtitleBodyMemo()
        var loads = 0
        assertEquals("body", memo.getOrLoad("a") { loads++; "body" })
        assertEquals("body", memo.getOrLoad("a") { loads++; "other" })
        assertEquals(1, loads)
    }

    @Test
    fun `concurrent requests share one load`() = runTest {
        val memo = SubtitleBodyMemo()
        val gate = CompletableDeferred<Unit>()
        var loads = 0
        val first = async { memo.getOrLoad("a") { loads++; gate.await(); "body" } }
        val second = async { memo.getOrLoad("a") { loads++; "other" } }
        runCurrent()
        gate.complete(Unit)
        assertEquals("body", first.await())
        assertEquals("body", second.await())
        assertEquals(1, loads)
    }

    @Test
    fun `a waiter takes over when the loader is cancelled`() = runTest {
        val memo = SubtitleBodyMemo()
        val never = CompletableDeferred<String>()
        val loader = launch { memo.getOrLoad("a") { never.await() } }
        runCurrent()
        val waiter = async { memo.getOrLoad("a") { "body" } }
        runCurrent()
        loader.cancel()
        assertEquals("body", waiter.await())
    }

    @Test
    fun `a failure is not remembered`() = runTest {
        val memo = SubtitleBodyMemo()
        val failure = runCatching { memo.getOrLoad("a") { error("404") } }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals("body", memo.getOrLoad("a") { "body" })
    }

    @Test
    fun `the oldest body is dropped past the entry limit`() = runTest {
        val memo = SubtitleBodyMemo(maxEntries = 2)
        memo.getOrLoad("a") { "1" }
        memo.getOrLoad("b") { "2" }
        memo.getOrLoad("c") { "3" }
        assertEquals(listOf("b", "c"), memo.cachedKeys())
    }
}
