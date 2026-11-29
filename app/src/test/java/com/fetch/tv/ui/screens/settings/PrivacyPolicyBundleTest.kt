package com.fetch.tv.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** About shows the privacy policy on the TV from a bundled copy, which must match PRIVACY.md (#902). */
class PrivacyPolicyBundleTest {
    @Test
    fun `the bundled privacy policy matches PRIVACY md`() {
        assertEquals(
            "Copy PRIVACY.md to app/src/main/res/raw/privacy_policy.md",
            File("../PRIVACY.md").readText(),
            File("src/main/res/raw/privacy_policy.md").readText()
        )
    }
}
