package com.fetch.tv.core.util

import com.fetch.tv.core.parental.ProfilePinHasher
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The portable SHA-256, HMAC and PBKDF2 (CryptoPortable.kt, used on tvOS) against the JDK's.
 * ProfilePinHasher's stored hashes are synced and backed up, so they must match byte for byte.
 */
class CryptoParityTest {

    private val random = Random(2026)

    @Test
    fun `sha256 matches MessageDigest at every length around the block boundaries`() {
        for (size in (0..300) + listOf(1000, 4096, 10_000)) {
            val data = random.nextBytes(size)
            assertArrayEquals("length $size", MessageDigest.getInstance("SHA-256").digest(data), portableSha256(data))
        }
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            portableSha256("abc".encodeToByteArray()).toLowerHex()
        )
    }

    @Test
    fun `hmac matches javax crypto Mac for keys shorter and longer than a block`() {
        for (keySize in (1..140) + listOf(200, 1000)) {
            val key = random.nextBytes(keySize)
            val message = random.nextBytes(random.nextInt(0, 300))
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
            assertArrayEquals("key $keySize", mac.doFinal(message), portableHmacSha256(key, message))
        }
    }

    @Test
    fun `pbkdf2 matches SecretKeyFactory`() {
        val passwords = listOf(
            "", "0", "1234", "00000000", "99999999", "pässwörd", "€", "😀",
            "\uD83D", "a\uDE00b", "x".repeat(64), "y".repeat(65), "z".repeat(200)
        ) + List(40) { random.nextInt(0, 100_000_000).toString() }
        for (password in passwords) {
            for (iterations in listOf(1, 2, 3, 100)) {
                for (keyBits in listOf(8, 128, 256, 257, 512, 800)) {
                    val salt = random.nextBytes(random.nextInt(1, 40))
                    assertSameOutcome(
                        "$password/$iterations/$keyBits",
                        { pbkdf2HmacSha256(password, salt, iterations, keyBits).toList() },
                        { portablePbkdf2HmacSha256(password, salt, iterations, keyBits).toList() }
                    )
                }
            }
        }
        // The count ProfilePinHasher uses.
        val salt = random.nextBytes(16)
        assertArrayEquals(pbkdf2HmacSha256("2580", salt, 20_000, 256), portablePbkdf2HmacSha256("2580", salt, 20_000, 256))
    }

    @Test
    fun `pbkdf2 refuses what PBEKeySpec refuses`() {
        val cases = listOf(
            Triple(ByteArray(0), 1, 256),
            Triple(ByteArray(4), 0, 256),
            Triple(ByteArray(4), -1, 256),
            Triple(ByteArray(4), 1, 0),
            Triple(ByteArray(4), 1, -8),
            Triple(ByteArray(4), 1, 7)
        )
        for ((salt, iterations, keyBits) in cases) {
            assertSameOutcome(
                "salt ${salt.size}/$iterations/$keyBits",
                { pbkdf2HmacSha256("1234", salt, iterations, keyBits).toList() },
                { portablePbkdf2HmacSha256("1234", salt, iterations, keyBits).toList() }
            )
        }
    }

    @Test
    fun `a stored pin hash verifies with the portable derivation`() {
        val encoded = ProfilePinHasher.hash("4321")
        val (_, iterations, saltHex, hashHex) = encoded.split(":")
        val salt = saltHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertEquals(hashHex, portablePbkdf2HmacSha256("4321", salt, iterations.toInt(), 256).toLowerHex())
    }

    @Test
    fun `constantTimeEquals and toLowerHex match the JDK`() {
        repeat(2000) {
            val a = random.nextBytes(random.nextInt(0, 6))
            val b = if (random.nextBoolean()) a.copyOf() else random.nextBytes(random.nextInt(0, 6))
            assertEquals(MessageDigest.isEqual(a, b), constantTimeEquals(a, b))
            assertEquals(a.joinToString("") { "%02x".format(it) }, a.toLowerHex())
        }
    }

    @Test
    fun `secure random bytes are the size asked for`() {
        assertEquals(0, secureRandomBytes(0).size)
        assertEquals(16, secureRandomBytes(16).size)
        assertTrue(!secureRandomBytes(32).contentEquals(secureRandomBytes(32)))
    }
}
