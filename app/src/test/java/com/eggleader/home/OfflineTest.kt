package com.eggleader.home

import com.eggleader.home.domain.json
import com.eggleader.home.model.Song
import java.io.*
import java.security.*
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

class OfflineTest {
    @Test
    fun timeDoesNotRunBackwardsAndFailsClosedOnReboot() {
        val t = ProofClock(10, 1_000_000L, 10L)
        assertTrue(t.copy(wall = t.wall + 500, uptime = 510).valid(t, 1010))
        assertFalse(t.copy(wall = t.wall - 1).valid(t, 1010))
        assertFalse(t.copy(boot = 11).valid(t, 1010))
        assertFalse(t.copy(wall = t.wall + 10000, uptime = 10010).valid(t, 1010))
        assertFalse(t.copy(uptime = 300000).valid(t, 99999))
    }

    @Test
    fun blockSeekWorksOnlyUnderCorrectAccountKeyAndChunkNumber() {
        val k = SecretKeySpec(ByteArray(32) { 1 }, "AES")
        val raw = ByteArray(CHUNK + 400) { it.toByte() }
        val a = encryptChunk(k, "test", 0, raw.take(CHUNK).toByteArray())
        val b = encryptChunk(k, "test", 1, raw.copyOfRange(CHUNK, raw.size))
        val f = File.createTempFile("audio", "bin")
        try {
            f.writeBytes(a + b)
            assertEquals(packed(raw.size.toLong()), f.length())
            Blocks(RandomAccessFile(f, "r"), "test", raw.size.toLong(), k).use { blocks ->
                val arr = ByteArray(21)
                assertEquals(21, blocks.read(CHUNK + 5L, arr, 0, 21))
                assertArrayEquals(raw.copyOfRange(CHUNK + 5, CHUNK + 26), arr)
                assertEquals(1, blocks.read(CHUNK - 1L, arr, 0, 3))
            }
            assertThrows(GeneralSecurityException::class.java) { decryptChunk(k, "test", 1, a) }
            assertThrows(GeneralSecurityException::class.java) {
                decryptChunk(SecretKeySpec(ByteArray(32), "AES"), "test", 0, a)
            }
            a[100] = a[100].inc()
            assertThrows(GeneralSecurityException::class.java) { decryptChunk(k, "test", 0, a) }
        } finally {
            f.delete()
        }
    }

    @Test
    fun unknownControllersCannotBrowse() {
        assertEquals(0, controllerRights(false, false, false))
        assertEquals(1, controllerRights(false, true, false))
        assertEquals(2, controllerRights(false, false, true))
    }

    @Test
    fun grantProofChecksExpiryDeviceAndAccount() {
        val signing = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val instance = digest(signing.public.encoded)
        val key = encoded(signing.public.encoded)
        val song = Song(10, 5, "T", "A", "", 0, version = "b".repeat(64))
        fun read(device: String, uid: Long, expiry: Long) {
            val body =
                json(
                        "kind" to "music",
                        "instance" to instance,
                        "server" to 10,
                        "track" to "5",
                        "version" to song.version,
                        "user" to 1,
                        "device" to "fixture",
                        "size" to 200,
                        "issued" to 0,
                        "expires" to expiry,
                        "sha256" to "a".repeat(64),
                    )
                    .toString()
                    .toByteArray()
            val sig =
                Signature.getInstance("SHA256withECDSA").run {
                    initSign(signing.private)
                    update(body)
                    sign()
                }
            grantFields(
                json("payload" to encoded(body), "signature" to encoded(sig)),
                instance,
                key,
                device,
                uid,
                song,
            )
        }
        read("fixture", 1, 259200)
        assertThrows(IllegalArgumentException::class.java) { read("foreign", 1, 1000) }
        assertThrows(IllegalArgumentException::class.java) { read("fixture", 2, 1000) }
        assertThrows(IllegalArgumentException::class.java) { read("fixture", 1, 259201) }
    }
}
