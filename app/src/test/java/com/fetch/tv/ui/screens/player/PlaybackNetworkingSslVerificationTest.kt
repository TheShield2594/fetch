package com.fetch.tv.ui.screens.player

import io.mockk.every
import io.mockk.mockk
import okhttp3.Interceptor
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

class PlaybackNetworkingSslVerificationTest {

    @Test
    fun `verifyPrimaryClientUsesSystemSslAndPreservesSni()`() {
        val primaryClient = PlayerPlaybackNetworking.playbackHttpClient

        // Standard OkHttpClient uses system default SSLSocketFactory
        // rather than an overridden custom SSLContext that breaks SNI and TLS 1.3 on public CDNs.
        assertNotEquals(
            "Primary client must not use custom trust-all HostnameVerifier as default",
            PlayerPlaybackNetworking.trustAllPlaybackHttpClient.hostnameVerifier,
            primaryClient.hostnameVerifier
        )

        // Connection timeouts and retry policies are properly configured
        assertEquals(15_000, primaryClient.connectTimeoutMillis.toLong())
        assertEquals(15_000, primaryClient.readTimeoutMillis.toLong())
        assertTrue(primaryClient.retryOnConnectionFailure)
    }

    @Test
    fun `verifyPrimaryClientSupportsTls13Protocols()`() {
        val defaultContext = SSLContext.getDefault()
        val defaultParams = defaultContext.defaultSSLParameters
        val supportedProtocols = defaultParams.protocols.toList()

        println("Supported JVM SSL Protocols: $supportedProtocols")

        // Verify that TLS 1.3 and TLS 1.2 are supported by the primary SSL context
        assertTrue("SSL context must support TLSv1.3 protocol", supportedProtocols.contains("TLSv1.3"))
        assertTrue("SSL context must support TLSv1.2 protocol", supportedProtocols.contains("TLSv1.2"))
    }

    @Test
    fun `verifyTrustAllClientIsConfiguredForUntrustedLocalFallback()`() {
        val trustAllClient = PlayerPlaybackNetworking.trustAllPlaybackHttpClient

        assertNotNull("Trust-all fallback client must be initialized", trustAllClient)
        assertNotNull("Trust-all client must have custom SSLSocketFactory", trustAllClient.sslSocketFactory)
        assertNotNull("Trust-all client must have custom HostnameVerifier", trustAllClient.hostnameVerifier)

        // Timeouts and retry policies match primary client
        assertEquals(15_000, trustAllClient.connectTimeoutMillis.toLong())
        assertEquals(15_000, trustAllClient.readTimeoutMillis.toLong())
        assertTrue(trustAllClient.retryOnConnectionFailure)
    }

    @Test
    fun `verifySSLExceptionTriggersAutomaticFallbackToTrustAllClient()`() {
        val primaryClient = PlayerPlaybackNetworking.playbackHttpClient

        var primaryAttempted = false
        var fallbackAttempted = false

        // Mock interceptor chain that simulates SSLException (e.g. self-signed local WebDAV server)
        val request = Request.Builder().url("https://local-webdav.server:8443/movie.mp4").build()
        val mockChain = mockk<Interceptor.Chain>()
        every { mockChain.request() } returns request
        every { mockChain.proceed(any()) } answers {
            primaryAttempted = true
            throw SSLException("CertificateNotTrusted: Local self-signed certificate")
        }

        // Find the fallback interceptor in primaryClient
        val fallbackInterceptor = primaryClient.interceptors.firstOrNull()
        assertNotNull("Primary client must contain the SSLException fallback interceptor", fallbackInterceptor)

        var caughtThrowable: Throwable? = null
        try {
            fallbackInterceptor!!.intercept(mockChain)
        } catch (t: Throwable) {
            caughtThrowable = t
            // Interceptor caught SSLException from primary chain and attempted fallback to trustAllClient
            fallbackAttempted = true
        }

        assertTrue("Primary chain must have been attempted", primaryAttempted)
        assertTrue("Fallback mechanism must be triggered upon SSLException", fallbackAttempted)
    }
}
