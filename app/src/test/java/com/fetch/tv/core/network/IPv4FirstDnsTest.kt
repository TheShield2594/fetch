package com.fetch.tv.core.network

import com.fetch.tv.ui.screens.player.PlayerPlaybackNetworking
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList

/** A host with both kinds of address is connected to over IPv4, by every client the app starts from. */
class IPv4FirstDnsTest {

    private val v4 = InetAddress.getByAddress("media.test", byteArrayOf(127, 0, 0, 1))
    private val v6 = InetAddress.getByAddress("media.test", ByteArray(16).also { it[15] = 1 })

    @Test
    fun `the shared client connects over IPv4 first`() = assertIpv4First(SharedHttpClient.root)

    @Test
    fun `the playback client connects over IPv4 first`() = assertIpv4First(PlayerPlaybackNetworking.playbackHttpClient)

    private fun assertIpv4First(client: OkHttpClient) {
        val tried = CopyOnWriteArrayList<InetAddress>()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))
            server.start(v4, 0)
            client.newBuilder()
                .dns(IPv4FirstDns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> = listOf(v6, v4)
                }))
                .eventListener(object : EventListener() {
                    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                        tried += inetSocketAddress.address
                    }
                })
                .proxy(Proxy.NO_PROXY)
                .build()
                .newCall(Request.Builder().url("http://media.test:${server.port}/").build())
                .execute()
                .use { assertEquals("ok", it.body.string()) }
        }
        assertEquals(listOf(true), tried.map { it is Inet4Address })
    }
}
