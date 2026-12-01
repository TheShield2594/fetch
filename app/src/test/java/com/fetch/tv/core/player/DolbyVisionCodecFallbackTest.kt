package com.fetch.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DolbyVisionCodecFallbackTest {

    @Test
    fun googleDecodersAreSoftwareBeforeApi29() {
        assertEquals(
            DvCodecFlags(hardwareAccelerated = false, softwareOnly = true, vendor = false),
            dvCodecFlagsFromName("OMX.google.hevc.decoder")
        )
        assertEquals(
            DvCodecFlags(hardwareAccelerated = false, softwareOnly = true, vendor = false),
            dvCodecFlagsFromName("omx.GOOGLE.something")
        )
    }

    @Test
    fun otherDecodersAreTheVendorsHardwareBeforeApi29() {
        assertEquals(
            DvCodecFlags(hardwareAccelerated = true, softwareOnly = false, vendor = true),
            dvCodecFlagsFromName("c2.amlogic.dolby-vision.dvhe.decoder")
        )
        assertEquals(
            DvCodecFlags(hardwareAccelerated = true, softwareOnly = false, vendor = true),
            dvCodecFlagsFromName("OMX.MTK.VIDEO.DECODER.DVHE")
        )
    }

    @Test
    fun aCodecThatCouldBeCreatedIsNotProbedAgain() {
        var probes = 0
        val cache = SuccessOnlyProbeCache { probes++; true }

        assertTrue(cache.isUsable("c2.dv"))
        assertTrue(cache.isUsable("c2.dv"))

        assertEquals(1, probes)
    }

    @Test
    fun aFailedProbeIsTriedAgainNextTime() {
        var available = false
        var probes = 0
        val cache = SuccessOnlyProbeCache { probes++; available }

        assertFalse(cache.isUsable("c2.dv"))
        available = true
        assertTrue(cache.isUsable("c2.dv"))
        assertTrue(cache.isUsable("c2.dv"))

        assertEquals(2, probes)
    }

    @Test
    fun eachCodecIsProbedOnItsOwn() {
        val probed = mutableListOf<String>()
        val cache = SuccessOnlyProbeCache { probed += it; it == "good" }

        assertTrue(cache.isUsable("good"))
        assertFalse(cache.isUsable("bad"))
        assertFalse(cache.isUsable("bad"))

        assertEquals(listOf("good", "bad", "bad"), probed)
    }
}
