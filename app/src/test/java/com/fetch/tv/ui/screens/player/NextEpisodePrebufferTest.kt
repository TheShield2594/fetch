package com.fetch.tv.ui.screens.player

import com.fetch.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextEpisodePrebufferTest {
    private fun stream(infoHash: String?, fileIdx: Int?) = Stream(
        name = null, title = null, description = null, url = "https://debrid.example/d/abc/E02.mkv", ytId = null,
        infoHash = infoHash, fileIdx = fileIdx, externalUrl = null, behaviorHints = null,
        addonName = "Addon", addonLogo = null
    )

    @Test
    fun `the next episode is written under the key its player will read`() {
        // A torrent file keys on its hash and index, whatever debrid link it gets.
        assertEquals("abcdef:3", vodCacheKeyFor(stream("ABCDEF", 3)))
        // Without a file index the player keys on the url, and so does the prefetch.
        assertNull(vodCacheKeyFor(stream("ABCDEF", null)))
        assertNull(vodCacheKeyFor(stream(null, null)))
    }
}
