package com.fetch.tv.core.nativelibs

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.decoder.iamf.IamfLibrary
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The rebuilt IAMF decoder (#663, #685) decodes a real stream end to end.
 *
 * `assets/media/sample_iamf.mp4` is androidx/media's own test file
 * (`libraries/test_data/src/test/assets/media/mp4/sample_iamf.mp4` at commit 8c6678b6,
 * Apache License 2.0). The workflow runs this on a 4 KB-page and a 16 KB-page image, so both the
 * old page size and the new one are covered by the same rebuilt natives.
 */
@RunWith(AndroidJUnit4::class)
class IamfPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before
    fun enabled() {
        NativeSmoke.assumeEnabled()
        assumeTrue("libiamf is not bundled for this ABI", IamfLibrary.isAvailable())
    }

    @Test
    fun samplePlaysToTheEndThroughLibiamf() {
        val ended = CountDownLatch(1)
        var error: PlaybackException? = null
        var decoderName: String? = null
        var renderedBuffers = 0
        lateinit var player: ExoPlayer
        // The sample is in the test APK's assets, not the app's, so asset:/// (which reads the
        // target context's assets) can't open it. Copy it out and play the file.
        val sample = File(context.cacheDir, "sample_iamf.mp4")
        instrumentation.context.assets.open("media/sample_iamf.mp4").use { input ->
            sample.outputStream().use { input.copyTo(it) }
        }

        val main = Handler(Looper.getMainLooper())
        main.post {
            val renderers = DefaultRenderersFactory(context)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            player = ExoPlayer.Builder(context, renderers).build()
            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    name: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long
                ) {
                    decoderName = name
                }
            })
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) {
                        renderedBuffers = player.audioDecoderCounters?.renderedOutputBufferCount ?: 0
                        ended.countDown()
                    }
                }

                override fun onPlayerError(e: PlaybackException) {
                    error = e
                    ended.countDown()
                }
            })
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(sample)))
            player.volume = 0f
            player.prepare()
            player.play()
        }

        val finished = ended.await(PLAYBACK_TIMEOUT_S, TimeUnit.SECONDS)
        instrumentation.runOnMainSync { player.release() }
        sample.delete()

        assertNull("Playback failed: ${error?.errorCodeName}", error)
        assertTrue("Playback did not end within ${PLAYBACK_TIMEOUT_S}s", finished)
        assertTrue(
            "Audio was decoded by '$decoderName', not libiamf",
            decoderName?.contains("iamf", ignoreCase = true) == true
        )
        assertTrue("libiamf rendered no output buffers", renderedBuffers > 0)
    }

    private companion object {
        const val PLAYBACK_TIMEOUT_S = 60L
    }
}
