package com.fetch.tv.core.nativelibs

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.anilbeesetti.nextlib.mediainfo.MediaInfo
import io.github.anilbeesetti.nextlib.mediainfo.MediaInfoBuilder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import javax.net.ServerSocketFactory
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The rebuilt media info library (#1728, `scripts/rebuild_nextlib_mediainfo.sh`) reads a stream the
 * way frame rate matching does: from a file, and over HTTP and HTTPS (its own FFmpeg and mbedTLS).
 *
 * The library ships for every ABI, so unlike the decoder smoke tests this also runs in the
 * required instrumented job. `sample_23976.mkv` is a generated test pattern (H.264 and AC-3), and
 * `localhost_test_server.p12` a self-signed key made for this test and used nowhere else.
 */
@RunWith(AndroidJUnit4::class)
class MediaInfoProbeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val sample = asset("sample_23976.mkv")

    @Test
    fun readsALocalFileAndDecodesAFrame() {
        val file = File(context.cacheDir, "sample_23976.mkv").apply { writeBytes(sample) }
        try {
            val info = probe(Uri.fromFile(file))
            try {
                assertSample(info)
                assertNotNull("No frame decoded", info.getFrameAt(0))
            } finally {
                info.release()
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun readsOverHttp() = serving(ServerSocketFactory.getDefault()) { port ->
        probe(Uri.parse("http://127.0.0.1:$port/sample.mkv")).let { assertSample(it); it.release() }
    }

    @Test
    fun readsOverHttps() {
        val password = "android".toCharArray()
        val keys = KeyStore.getInstance("PKCS12").apply { load(asset("localhost_test_server.p12").inputStream(), password) }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password) }
        val tls = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        serving(tls.serverSocketFactory) { port ->
            probe(Uri.parse("https://127.0.0.1:$port/sample.mkv")).let { assertSample(it); it.release() }
        }
    }

    private fun probe(uri: Uri): MediaInfo {
        val info = MediaInfoBuilder().from(context = context, uri = uri).build()
        assertNotNull("$uri could not be read", info)
        return info!!
    }

    private fun assertSample(info: MediaInfo) {
        val video = info.videoStream
        assertNotNull("No video stream", video)
        assertEquals(24000 / 1001.0, video!!.frameRate, 0.001)
        assertEquals(160, video.frameWidth)
        assertEquals(90, video.frameHeight)
        assertEquals(listOf("eng"), info.audioStreams.map { it.language })
    }

    /** Runs [block] with the sample served on the port it is given. */
    private fun serving(factory: ServerSocketFactory, block: (port: Int) -> Unit) {
        val server: ServerSocket = factory.createServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                // The library may hang up early, and closing the server ends accept(): neither is a failure.
                runCatching {
                    server.accept().use { socket ->
                        val request = socket.getInputStream().bufferedReader()
                        while (!request.readLine().isNullOrEmpty()) { /* skip the headers */ }
                        socket.getOutputStream().run {
                            write("HTTP/1.1 200 OK\r\nContent-Type: video/x-matroska\r\nContent-Length: ${sample.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(sample)
                            flush()
                        }
                    }
                }
            }
        }
        server.use { block(it.localPort) }
    }

    private fun asset(name: String): ByteArray = instrumentation.context.assets.open("media/$name").use { it.readBytes() }
}
