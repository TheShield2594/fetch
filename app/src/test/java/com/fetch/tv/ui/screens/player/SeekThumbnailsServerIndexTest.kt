package com.fetch.tv.ui.screens.player

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo

/** Server thumbnails through [SeekThumbnails]: misses while a download cools down don't end them (#659). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SeekThumbnailsServerIndexTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val thumbnails = SeekThumbnails(context)
    private val url = "https://jellyfin.example/videos/1/master.m3u8"

    @Before
    fun unmeteredNetwork() {
        // Robolectric reports a mobile (metered) network by default; thumbnails skip metered data.
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        shadowOf(connectivity).setActiveNetworkInfo(
            ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,
                0,
                true,
                NetworkInfo.State.CONNECTED
            )
        )
    }

    @After
    fun tearDown() = thumbnails.close()

    /** Misses [missesFirst] times (a download in its cooldown), then answers. */
    private class FlakyIndex(private var missesFirst: Int) : ServerSeekThumbnailIndex {
        var calls = 0
        override fun frameAt(positionMs: Long): ServerThumbnail? {
            calls++
            if (missesFirst-- > 0) return null
            return ServerThumbnail(positionMs, Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888))
        }
    }

    private fun awaitCalls(index: FlakyIndex, calls: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (index.calls < calls && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(calls, index.calls)
    }

    @Test
    fun `misses from the server index don't give up on the stream, and the retry shows a frame`() {
        val index = FlakyIndex(missesFirst = 5)
        thumbnails.useServerIndex(url, index)
        // More misses than the retriever's give-up limit, one seek at a time.
        repeat(5) { attempt ->
            thumbnails.request(url, emptyMap(), targetMs = 10_000L * (attempt + 1), isLive = false)
            awaitCalls(index, attempt + 1)
        }
        thumbnails.request(url, emptyMap(), targetMs = 60_000L, isLive = false)
        awaitCalls(index, 6)
        val deadline = System.currentTimeMillis() + 5_000
        while (thumbnails.frame.value == null && System.currentTimeMillis() < deadline) Thread.sleep(10)
        val frame = thumbnails.frame.value
        assertNotNull(frame)
        assertEquals(60_000L, frame!!.positionMs)
    }
}
