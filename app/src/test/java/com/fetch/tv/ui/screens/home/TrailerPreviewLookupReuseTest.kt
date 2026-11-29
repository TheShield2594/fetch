package com.fetch.tv.ui.screens.home

import kotlinx.coroutines.Job
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #746: an A -> B -> A focus flick must start a fresh lookup for A when A's first lookup was
 * cancelled, even if that cancelled job is still stuck in a blocking request.
 */
class TrailerPreviewLookupReuseTest {

    @Test
    fun `a live lookup for the same item is reused`() {
        val job = Job()
        assertTrue(isTrailerPreviewLookupReusable(job, "a", "a"))
    }

    @Test
    fun `a cancelled lookup for the same item is not reused`() {
        val job = Job()
        job.cancel()
        assertFalse(isTrailerPreviewLookupReusable(job, "a", "a"))
    }

    @Test
    fun `a live lookup for another item is not reused`() {
        val job = Job()
        assertFalse(isTrailerPreviewLookupReusable(job, "b", "a"))
    }

    @Test
    fun `no lookup in flight is not reused`() {
        assertFalse(isTrailerPreviewLookupReusable(null, null, "a"))
    }
}
