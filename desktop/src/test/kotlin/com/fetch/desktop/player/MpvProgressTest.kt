package com.fetch.desktop.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import kotlin.concurrent.thread

class MpvProgressTest {

    @Test
    fun `reads mpv's position and duration and keeps the last position when mpv quits`() = runBlocking {
        val socket = Files.createTempDirectory("mpv-test").resolve("mpv.sock").toFile()
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).apply { bind(UnixDomainSocketAddress.of(socket.toPath())) }
        val received = StringBuilder()
        // Plays mpv's side: read the observe commands, push property changes, then quit.
        val fakeMpv = thread {
            server.accept().use { client ->
                val buffer = ByteBuffer.allocate(1024)
                client.read(buffer)
                received.append(String(buffer.array(), 0, buffer.position()))
                val events = listOf(
                    """{"event":"property-change","id":2,"name":"duration","data":3000.0}""",
                    """{"event":"property-change","id":1,"name":"time-pos","data":1200.5}""",
                    """{"request_id":0,"error":"success"}""",
                    """{"event":"end-file","reason":"eof","playlist_entry_id":1}""",
                    // mpv clears time-pos as it shuts down.
                    """{"event":"property-change","id":1,"name":"time-pos"}"""
                ).joinToString("\n", postfix = "\n")
                client.write(ByteBuffer.wrap(events.toByteArray()))
            }
            server.close()
        }
        val process = ProcessBuilder("sleep", "10").start()
        try {
            val samples = mutableListOf<MpvProgress.Sample>()
            val ending = withContext(Dispatchers.IO) {
                MpvProgress.followToEnd(socket, process, intervalMs = 0) { samples += it }
            }
            val last = ending.last
            assertTrue("played to the end, for Up Next", ending.reachedEnd)
            fakeMpv.join()
            assertEquals(MpvProgress.Sample(1200.5, 3000.0), last)
            assertTrue(samples.isNotEmpty())
            assertTrue("observes time-pos", "\"time-pos\"" in received)
            assertTrue("observes duration", "\"duration\"" in received)
            assertFalse("cleans up the socket", socket.exists())
        } finally {
            process.destroy()
        }
    }

    @Test
    fun `a planned skip sends mpv a seek and an on-screen note`() = runBlocking {
        val socket = Files.createTempDirectory("mpv-test").resolve("mpv.sock").toFile()
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).apply { bind(UnixDomainSocketAddress.of(socket.toPath())) }
        val received = StringBuilder()
        val fakeMpv = thread {
            server.accept().use { client ->
                val buffer = ByteBuffer.allocate(4096)
                client.read(buffer) // the observe commands
                buffer.clear()
                client.write(ByteBuffer.wrap("{\"event\":\"property-change\",\"id\":1,\"name\":\"time-pos\",\"data\":301.0}\n".toByteArray()))
                client.read(buffer)
                received.append(String(buffer.array(), 0, buffer.position()))
            }
            server.close()
        }
        val process = ProcessBuilder("sleep", "10").start()
        try {
            withContext(Dispatchers.IO) {
                MpvProgress.followToEnd(
                    socket,
                    process,
                    onPosition = { pos -> if (pos > 300) MpvProgress.Seek(330.0, "Skipped intro") else null }
                ) {}
            }
            fakeMpv.join()
            assertTrue(received.toString(), "\"seek\",330.0,\"absolute\"" in received)
            assertTrue("\"show-text\",\"Skipped intro\"" in received)
        } finally {
            process.destroy()
        }
    }

    @Test
    fun `reports pause changes and sends commands for the desktop's media controls (#762)`() = runBlocking {
        val socket = Files.createTempDirectory("mpv-test").resolve("mpv.sock").toFile()
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).apply { bind(UnixDomainSocketAddress.of(socket.toPath())) }
        val received = StringBuilder()
        val fakeMpv = thread {
            server.accept().use { client ->
                val buffer = ByteBuffer.allocate(4096)
                // The observe commands, then the command sent once connected.
                while (!String(buffer.array(), 0, buffer.position()).contains("cycle")) client.read(buffer)
                received.append(String(buffer.array(), 0, buffer.position()))
                val events = listOf(
                    """{"event":"property-change","id":3,"name":"pause","data":true}""",
                    """{"event":"property-change","id":3,"name":"pause","data":false}""",
                    """{"event":"property-change","id":4,"name":"volume","data":50.0}""",
                    """{"event":"property-change","id":5,"name":"speed","data":2.0}"""
                ).joinToString("\n", postfix = "\n")
                client.write(ByteBuffer.wrap(events.toByteArray()))
            }
            server.close()
        }
        val process = ProcessBuilder("sleep", "10").start()
        try {
            val pauses = mutableListOf<Boolean>()
            val levels = mutableListOf<Pair<String, Double>>()
            withContext(Dispatchers.IO) {
                MpvProgress.followToEnd(
                    socket, process,
                    onCommands = { send -> send(listOf("""{"command":["cycle","pause"]}""")) },
                    onPause = { pauses += it },
                    onLevel = { name, value -> levels += name to value }
                ) {}
            }
            fakeMpv.join()
            assertTrue(received.toString(), "\"observe_property\",3,\"pause\"" in received)
            assertTrue(received.toString(), "[\"cycle\",\"pause\"]" in received)
            assertEquals(listOf(true, false), pauses)
            assertTrue(received.toString(), "\"observe_property\",4,\"volume\"" in received && "\"observe_property\",5,\"speed\"" in received)
            assertEquals(listOf("volume" to 50.0, "speed" to 2.0), levels)
        } finally {
            process.destroy()
        }
    }

    @Test
    fun `gives up when mpv exits before opening its socket`() = runBlocking {
        val socket = Files.createTempDirectory("mpv-test").resolve("never.sock").toFile()
        val process = ProcessBuilder("true").start().also { it.waitFor() }
        assertEquals(MpvProgress.Ending(null, reachedEnd = false), MpvProgress.followToEnd(socket, process) {})
    }
}
