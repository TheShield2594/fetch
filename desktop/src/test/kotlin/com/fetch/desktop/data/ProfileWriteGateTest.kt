package com.fetch.desktop.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProfileWriteGateTest {
    @Test
    fun `a progress write in flight finishes before the deleted profile folder is removed`() {
        val root = Files.createTempDirectory("profile-write-gate").toFile()
        val dir = File(root, "profile-2").apply { mkdirs() }
        val gate = ProfileWriteGate<String>()
        val writerStarted = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        val writer = Thread {
            gate.drainPending { name ->
                writerStarted.countDown()
                releaseWriter.await(5, TimeUnit.SECONDS)
                File(dir, name).writeText("progress")
            }
        }
        assertTrue(gate.queuePending("progress.json") { writer.start() })
        assertTrue(writerStarted.await(5, TimeUnit.SECONDS))

        val closer = Thread {
            gate.closeAndDrain()
            dir.deleteRecursively()
        }
        closer.start()
        val deadline = System.currentTimeMillis() + 2000
        while (!closer.isAlive && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertTrue(closer.isAlive)
        Thread.sleep(100)
        assertTrue(closer.isAlive)
        assertTrue(dir.exists())

        releaseWriter.countDown()
        closer.join(5000)
        writer.join(5000)
        assertFalse(closer.isAlive)
        assertFalse(writer.isAlive)
        assertFalse(dir.exists())

        // Neither a normal write nor a queued progress write brings the folder back.
        assertNull(gate.run { File(dir, "late.json").writeText("x") })
        gate.drainPending { File(dir, "late-progress.json").writeText("x") }
        assertFalse(gate.queuePending("queued.json") { File(dir, "queued.json").writeText("x") })
        assertFalse(dir.exists())
        root.deleteRecursively()
    }
}
