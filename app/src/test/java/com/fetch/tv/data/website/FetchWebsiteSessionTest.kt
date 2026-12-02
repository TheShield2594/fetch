package com.fetch.tv.data.website

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class FetchWebsiteSessionTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("website_session_test", Context.MODE_PRIVATE)

    @Test
    fun `keeps the website address pairing found, across a restart`() {
        prefs.edit().clear().commit()
        FetchWebsiteStore(prefs).save(
            FetchWebsiteSession("http://192.168.1.25:7000", "token", "TV", webUrl = "http://nas.lan:8080")
        )
        val session = FetchWebsiteStore(prefs).session.value!!
        assertEquals("http://nas.lan:8080", session.webUrl)
        assertEquals("http://nas.lan:8080", session.websiteUrl)
    }

    @Test
    fun `without one, finds the website beside the API in the standard layouts`() {
        assertEquals("http://192.168.1.25:7002/", FetchWebsiteSession("http://192.168.1.25:7000", "t", "TV").websiteUrl)
        assertEquals("https://fetch.example.com/", FetchWebsiteSession("https://fetch.example.com/api", "t", "TV").websiteUrl)
        assertNull(FetchWebsiteSession("https://api.example.com", "t", "TV").websiteUrl)
    }

    @Test
    fun `pairing again without a website address forgets the old one`() {
        prefs.edit().clear().commit()
        val store = FetchWebsiteStore(prefs)
        store.save(FetchWebsiteSession("https://a.example/api", "t", "TV", webUrl = "https://a.example"))
        store.save(FetchWebsiteSession("https://b.example/api", "t", "TV"))
        assertNull(FetchWebsiteStore(prefs).session.value!!.webUrl)
    }
}
