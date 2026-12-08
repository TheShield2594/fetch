package com.fetch.tv.data.trailer

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TheShield2594/fetch#741: each cause of a failed extraction gets its own reason. #953: the
 * reasons don't depend on English text, and ciphered formats get their own.
 */
class YouTubeExtractionFailureTest {

    private val extractor = InAppYouTubeExtractor()

    @Test
    fun `a playable response is not a failure`() {
        assertNull(failureForPlayability("OK", null))
        assertNull(failureForPlayability(null, null))
    }

    @Test
    fun `playability statuses map to distinct reasons`() {
        assertEquals(
            YouTubeExtractionFailure.AGE_RESTRICTED,
            failureForPlayability("LOGIN_REQUIRED", "Sign in to confirm your age")
        )
        assertEquals(
            YouTubeExtractionFailure.RATE_LIMITED,
            failureForPlayability("LOGIN_REQUIRED", "Sign in to confirm you’re not a bot")
        )
        assertEquals(
            YouTubeExtractionFailure.SIGN_IN_REQUIRED,
            failureForPlayability("LOGIN_REQUIRED", "This video is private")
        )
        assertEquals(
            YouTubeExtractionFailure.REGION_BLOCKED,
            failureForPlayability("UNPLAYABLE", "The uploader has not made this video available in your country")
        )
        assertEquals(
            YouTubeExtractionFailure.SIGN_IN_REQUIRED,
            failureForPlayability("UNPLAYABLE", "Join this channel to get access to members-only content")
        )
        assertEquals(
            YouTubeExtractionFailure.LIVE_NOT_STARTED,
            failureForPlayability("LIVE_STREAM_OFFLINE", "Premieres in 2 hours")
        )
        assertEquals(
            YouTubeExtractionFailure.UNAVAILABLE,
            failureForPlayability("ERROR", "Video unavailable")
        )
    }

    @Test
    fun `the most specific refusal wins over a vague one`() {
        assertEquals(
            YouTubeExtractionFailure.AGE_RESTRICTED,
            mostSpecificFailure(listOf(YouTubeExtractionFailure.UNAVAILABLE, YouTubeExtractionFailure.AGE_RESTRICTED))
        )
        assertEquals(
            YouTubeExtractionFailure.REGION_BLOCKED,
            mostSpecificFailure(listOf(YouTubeExtractionFailure.REGION_BLOCKED, YouTubeExtractionFailure.SIGN_IN_REQUIRED))
        )
        assertNull(mostSpecificFailure(emptyList()))
    }

    @Test
    fun `a live video only uses the HLS manifest`() {
        assertEquals(listOf(PlaybackSourceKind.HLS_MANIFEST), extractor.sourcePreference(singleUrl = false, isLive = true))
        assertEquals(listOf(PlaybackSourceKind.HLS_MANIFEST), extractor.sourcePreference(singleUrl = true, isLive = true))
    }

    @Test
    fun `a localised LOGIN_REQUIRED is still a sign-in refusal`() {
        // hl=de: the English patterns can't read the reason, so the status decides.
        assertEquals(
            YouTubeExtractionFailure.SIGN_IN_REQUIRED,
            failureForPlayability("LOGIN_REQUIRED", "Dieses Video ist privat")
        )
        assertEquals(
            YouTubeExtractionFailure.UNAVAILABLE,
            failureForPlayability("UNPLAYABLE", "Dieses Video ist nicht verfügbar")
        )
    }

    @Test
    fun `structured fields classify a localised age gate and region block`() {
        assertEquals(
            YouTubeExtractionFailure.AGE_RESTRICTED,
            failureForPlayability(playabilitySignals(fixture("player_age_gate_de.json"), country = "DE"))
        )
        assertEquals(
            YouTubeExtractionFailure.REGION_BLOCKED,
            failureForPlayability(playabilitySignals(fixture("player_region_blocked_de.json"), country = "DE"))
        )
        // Asked from a listed country, the localised reason text falls back to "unavailable".
        assertEquals(
            YouTubeExtractionFailure.UNAVAILABLE,
            failureForPlayability(playabilitySignals(fixture("player_region_blocked_de.json"), country = "US"))
        )
        assertEquals(
            YouTubeExtractionFailure.AGE_RESTRICTED,
            failureForPlayability(PlayabilitySignals(status = "AGE_VERIFICATION_REQUIRED"))
        )
    }

    @Test
    fun `a response with only signatureCipher formats fails as cipher-only`() {
        val streamingData = fixture("player_cipher_only.json")["streamingData"] as Map<*, *>

        val ciphered = cipheredFormatCount(streamingData)

        assertEquals(3, ciphered)
        assertEquals(YouTubeExtractionFailure.CIPHER_ONLY, failureWithoutStreams(emptyList(), ciphered))
        assertNull(failureWithoutStreams(emptyList(), cipheredFormats = 0))
    }

    @Test
    fun `a property of the video beats cipher-only, and cipher-only beats unavailable`() {
        assertEquals(
            YouTubeExtractionFailure.AGE_RESTRICTED,
            failureWithoutStreams(listOf(YouTubeExtractionFailure.AGE_RESTRICTED), cipheredFormats = 2)
        )
        assertEquals(
            YouTubeExtractionFailure.CIPHER_ONLY,
            failureWithoutStreams(listOf(YouTubeExtractionFailure.UNAVAILABLE), cipheredFormats = 2)
        )
    }

    @Test
    fun `streams that all need the n transform need the JavaScript player`() {
        val withN = candidate(hasN = true)
        val plain = candidate(hasN = false)

        assertTrue(needsJavaScriptPlayer(listOf(withN), listOf(withN), hasManifest = false, cipheredFormats = 0))
        assertFalse(needsJavaScriptPlayer(listOf(withN), listOf(plain), hasManifest = false, cipheredFormats = 0))
        assertFalse(needsJavaScriptPlayer(listOf(withN), listOf(withN), hasManifest = true, cipheredFormats = 0))
        // Audio with a url, but every video format ciphered.
        assertTrue(needsJavaScriptPlayer(emptyList(), listOf(plain), hasManifest = false, cipheredFormats = 1))
        assertFalse(needsJavaScriptPlayer(emptyList(), listOf(plain), hasManifest = false, cipheredFormats = 0))
    }

    private fun fixture(name: String): Map<*, *> {
        val json = javaClass.getResourceAsStream("/youtube/$name")!!.bufferedReader().use { it.readText() }
        return Gson().fromJson(json, Map::class.java)
    }

    private fun candidate(hasN: Boolean) = StreamCandidate(
        client = "android",
        priority = 1,
        url = "https://rr1---sn-abc.googlevideo.com/videoplayback",
        score = 0.0,
        hasN = hasN,
        itag = "18",
        height = 360,
        fps = 30,
        ext = "mp4"
    )
}
