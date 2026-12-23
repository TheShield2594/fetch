package com.fetch.tv.data.remote.addon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AddonHealthTest {
    @Test
    fun `the stored format reads back and is the Android TV's`() {
        val health = AddonHealth("A")
            .plus(AddonHealthSample(AddonRequestOutcome.SUCCESS, 100, 10), null)
            .plus(AddonHealthSample(AddonRequestOutcome.ERROR, 50, 20, AddonRequestKind.CATALOG), "HTTP 502")
        val text = AddonHealthCodec.encode(mapOf("A" to health))
        assertEquals(mapOf("A" to health), AddonHealthCodec.decode(text))
        assertTrue(""""samples":[{"o":"SUCCESS","l":100,"t":10,"k":"STREAM"}""" in text)
    }

    @Test
    fun `an unreadable file is no history`() {
        assertEquals(emptyMap(), AddonHealthCodec.decode("not json"))
        assertEquals(emptyMap(), AddonHealthCodec.decode(""))
    }
}
