@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AudioDelayMediaSourceTest {

    private var delayUs = 150_000L
    private val childSource = mockk<MediaSource>(relaxed = true)
    private val childPeriod = mockk<MediaPeriod>(relaxed = true)
    private val videoChild = mockk<SampleStream>(relaxed = true)
    private val audioChild = mockk<SampleStream>(relaxed = true)

    /** What the child period was handed on its last selectTracks call. */
    private var lastChildStreams: List<SampleStream?> = emptyList()

    init {
        every { childSource.createPeriod(any(), any(), any()) } returns childPeriod
        every { childPeriod.selectTracks(any(), any(), any(), any(), any()) } answers {
            val streams = arg<Array<SampleStream?>>(2)
            lastChildStreams = streams.toList()
            streams[0] = videoChild
            streams[1] = audioChild
            streams[2] = null
            4_321L
        }
    }

    private val source = AudioDelayMediaSource(childSource) { delayUs }
    private val period = source.createPeriod(MediaSource.MediaPeriodId(Any()), mockk(relaxed = true), 0L)

    private fun selection(mimeType: String) = mockk<ExoTrackSelection> {
        every { selectedFormat } returns Format.Builder().setSampleMimeType(mimeType).build()
    }

    private val selections: Array<ExoTrackSelection?> = arrayOf(
        selection(MimeTypes.VIDEO_H265),
        selection(MimeTypes.AUDIO_E_AC3),
        null,
    )

    private fun selectTracks(streams: Array<SampleStream?> = arrayOfNulls(3)): Array<SampleStream?> {
        val position = period.selectTracks(selections, BooleanArray(3), streams, BooleanArray(3), 0L)
        assertEquals("the child's selected position is passed through", 4_321L, position)
        return streams
    }

    @Test
    fun `only the video stream is wrapped`() {
        val streams = selectTracks()
        assertNotSame(videoChild, streams[0])
        assertSame(audioChild, streams[1])
        assertNull(streams[2])
    }

    @Test
    fun `video samples are shifted earlier by the audio delay`() {
        every { videoChild.readData(any(), any(), any()) } answers {
            arg<DecoderInputBuffer>(1).timeUs = 1_000_000L
            C.RESULT_BUFFER_READ
        }
        val video = selectTracks()[0]!!
        val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)

        assertEquals(C.RESULT_BUFFER_READ, video.readData(FormatHolder(), buffer, 0))
        assertEquals(850_000L, buffer.timeUs)
    }

    @Test
    fun `the delay is read at every sample so changes apply at once`() {
        every { videoChild.readData(any(), any(), any()) } answers {
            arg<DecoderInputBuffer>(1).timeUs = 1_000_000L
            C.RESULT_BUFFER_READ
        }
        val video = selectTracks()[0]!!
        val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)

        delayUs = -200_000L
        video.readData(FormatHolder(), buffer, 0)
        assertEquals(1_200_000L, buffer.timeUs)
    }

    @Test
    fun `reads that return no sample are left untouched`() {
        every { videoChild.readData(any(), any(), any()) } answers {
            arg<DecoderInputBuffer>(1).timeUs = 1_000_000L
            C.RESULT_FORMAT_READ
        }
        val video = selectTracks()[0]!!
        val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)

        assertEquals(C.RESULT_FORMAT_READ, video.readData(FormatHolder(), buffer, 0))
        assertEquals(1_000_000L, buffer.timeUs)
    }

    @Test
    fun `skipping video moves the target by the delay and never below zero`() {
        val video = selectTracks()[0]!!

        video.skipData(1_000_000L)
        verify { videoChild.skipData(1_150_000L) }

        delayUs = -500_000L
        video.skipData(100_000L)
        verify { videoChild.skipData(0L) }
    }

    @Test
    fun `the child period sees its own streams and the wrapper is kept on reselection`() {
        val streams = selectTracks()
        val wrapper = streams[0]

        selectTracks(streams)

        assertSame("wrapper unwrapped for the child", videoChild, lastChildStreams[0])
        assertSame(audioChild, lastChildStreams[1])
        assertSame("same child stream keeps the same wrapper", wrapper, streams[0])
    }

    @Test
    fun `a new child stream gets a new wrapper`() {
        val first = selectTracks()[0]
        val replacement = mockk<SampleStream>(relaxed = true)
        every { childPeriod.selectTracks(any(), any(), any(), any(), any()) } answers {
            val streams = arg<Array<SampleStream?>>(2)
            streams[0] = replacement
            0L
        }
        val streams = arrayOf(first, null, null)
        period.selectTracks(selections, BooleanArray(3), streams, BooleanArray(3), 0L)

        assertNotSame(first, streams[0])
        streams[0]!!.skipData(0L)
        verify { replacement.skipData(150_000L) }
    }

    @Test
    fun `prepare callbacks report the wrapping period`() {
        val callback = mockk<MediaPeriod.Callback>(relaxed = true)
        period.prepare(callback, 7L)
        verify { childPeriod.prepare(period as MediaPeriod.Callback, 7L) }

        val asCallback = period as MediaPeriod.Callback
        asCallback.onPrepared(childPeriod)
        verify { callback.onPrepared(period) }

        asCallback.onContinueLoadingRequested(childPeriod)
        verify { callback.onContinueLoadingRequested(period) }
    }

    @Test
    fun `releasing the period releases the child period`() {
        source.releasePeriod(period)
        verify { childSource.releasePeriod(childPeriod) }
    }

    @Test
    fun `position queries are passed through to the child`() {
        every { childPeriod.bufferedPositionUs } returns 11L
        every { childPeriod.nextLoadPositionUs } returns 22L
        every { childPeriod.seekToUs(5L) } returns 6L
        every { childPeriod.readDiscontinuity() } returns 33L

        assertEquals(11L, period.bufferedPositionUs)
        assertEquals(22L, period.nextLoadPositionUs)
        assertEquals(6L, period.seekToUs(5L))
        assertEquals(33L, period.readDiscontinuity())
    }
}
