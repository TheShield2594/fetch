package com.fetch.tv.updater

import org.junit.Assert.assertEquals
import org.junit.Test

/** About's "What's new" for the installed version reads the release tagged v<versionName> (#902). */
class InstalledReleaseTagTest {
    @Test
    fun `the installed version's release tag is v and its version name`() {
        assertEquals("v1.9.7", installedReleaseTag("1.9.7"))
        assertEquals("v1.1.0-beta.8", installedReleaseTag("1.1.0-beta.8"))
        assertEquals("v1.9.7", installedReleaseTag("v1.9.7"))
    }
}
