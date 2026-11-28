package com.fetch.tv.data.trailer

import org.junit.Assert.assertEquals
import org.junit.Test

class InAppYouTubeExtractorAudioTrackTest {

    @Test
    fun `default audio track is preferred over a higher-bitrate alternate-language dub`() {
        val extractor = InAppYouTubeExtractor()
        val englishDefault = audioCandidate(url = "english", score = 64_000.0, isDefaultAudioTrack = true)
        val higherBitrateDub = audioCandidate(url = "french-dub", score = 128_000.0, isDefaultAudioTrack = false)

        val ranked = extractor.sortCandidates(listOf(higherBitrateDub, englishDefault))

        assertEquals(listOf("english", "french-dub"), ranked.map { it.url })
    }

    @Test
    fun `single-track audio with no audioTrack flag is treated as default`() {
        val extractor = InAppYouTubeExtractor()
        val onlyTrack = audioCandidate(url = "only-track", score = 64_000.0, isDefaultAudioTrack = true)

        val ranked = extractor.sortCandidates(listOf(onlyTrack))

        assertEquals(listOf("only-track"), ranked.map { it.url })
    }

    @Test
    fun `a multi-language video lists its tracks, the original first, each once`() {
        val audio = listOf(
            audioCandidate("fr-low", 64_000.0, false, trackId = "fr.3", trackName = "French"),
            audioCandidate("en-low", 64_000.0, true, trackId = "en.4", trackName = "English original"),
            audioCandidate("de", 64_000.0, false, trackId = "de.3", trackName = "German"),
            audioCandidate("fr-high", 128_000.0, false, trackId = "fr.3", trackName = "French")
        )

        assertEquals(
            listOf(
                YouTubeAudioTrack("en.4", "English original", isDefault = true),
                YouTubeAudioTrack("fr.3", "French", isDefault = false),
                YouTubeAudioTrack("de.3", "German", isDefault = false)
            ),
            audioTrackOptions(audio)
        )
    }

    @Test
    fun `a video with one audio track offers no choice`() {
        assertEquals(emptyList<YouTubeAudioTrack>(), audioTrackOptions(listOf(audioCandidate("only", 64_000.0, true))))
        assertEquals(
            emptyList<YouTubeAudioTrack>(),
            audioTrackOptions(listOf(audioCandidate("a", 64_000.0, true, trackId = "en.4"), audioCandidate("b", 128_000.0, true, trackId = "en.4")))
        )
    }

    @Test
    fun `a picked dub plays instead of the original, and a pick the video lacks falls back`() {
        val extractor = InAppYouTubeExtractor()
        val audio = listOf(
            audioCandidate("english", 128_000.0, true, trackId = "en.4"),
            audioCandidate("french-low", 64_000.0, false, trackId = "fr.3"),
            audioCandidate("french-high", 128_000.0, false, trackId = "fr.3")
        )

        assertEquals("french-high", extractor.sortCandidates(audioForTrack(audio, "fr.3")).first().url)
        assertEquals("english", extractor.sortCandidates(audioForTrack(audio, "ja.3")).first().url)
        assertEquals("english", extractor.sortCandidates(audioForTrack(audio, null)).first().url)
    }

    private fun audioCandidate(
        url: String,
        score: Double,
        isDefaultAudioTrack: Boolean,
        trackId: String? = null,
        trackName: String? = null
    ): StreamCandidate {
        return StreamCandidate(
            client = "android",
            priority = 1,
            url = url,
            score = score,
            hasN = false,
            itag = "140",
            height = 0,
            fps = 0,
            ext = "m4a",
            isDefaultAudioTrack = isDefaultAudioTrack,
            audioTrackId = trackId,
            audioTrackName = trackName
        )
    }
}
