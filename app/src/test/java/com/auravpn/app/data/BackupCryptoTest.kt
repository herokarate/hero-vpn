package com.auravpn.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCryptoTest {

    private val password = "كلمة-سر-قوية-123".toCharArray()
    private val plaintext =
        """{"profiles":[{"name":"x","link":"vless://secret"}]}"""
            .toByteArray(Charsets.UTF_8)

    @Test
    fun roundTrip() {
        val encrypted = BackupCrypto.encrypt(plaintext, password)
        assertFalse(encrypted.contentEquals(plaintext))
        assertArrayEquals(plaintext, BackupCrypto.decrypt(encrypted, password))
    }

    @Test
    fun roundTripEmptyAndLarge() {
        val empty = BackupCrypto.encrypt(ByteArray(0), password)
        assertArrayEquals(ByteArray(0), BackupCrypto.decrypt(empty, password))

        val large = ByteArray(200_000) { (it % 251).toByte() }
        val encrypted = BackupCrypto.encrypt(large, password)
        assertArrayEquals(large, BackupCrypto.decrypt(encrypted, password))
    }

    @Test
    fun formatHeader() {
        val encrypted = BackupCrypto.encrypt(plaintext, password)
        // magic "HVPK" + version + iterations(BE) + salt16 + iv12 + ct+tag16
        assertEquals('H'.code.toByte(), encrypted[0])
        assertEquals('V'.code.toByte(), encrypted[1])
        assertEquals('P'.code.toByte(), encrypted[2])
        assertEquals('K'.code.toByte(), encrypted[3])
        assertEquals(BackupCrypto.FORMAT_VERSION.toByte(), encrypted[4])
        val iterations = ((encrypted[5].toInt() and 0xFF) shl 24) or
            ((encrypted[6].toInt() and 0xFF) shl 16) or
            ((encrypted[7].toInt() and 0xFF) shl 8) or
            (encrypted[8].toInt() and 0xFF)
        assertEquals(BackupCrypto.ITERATIONS, iterations)
        assertTrue(iterations >= 200_000)
        assertEquals(16, BackupCrypto.SALT_BYTES)
        assertEquals(12, BackupCrypto.IV_BYTES)
        assertEquals(
            4 + 1 + 4 + 16 + 12 + plaintext.size + 16,
            encrypted.size
        )
        assertTrue(BackupCrypto.looksLikeBackup(encrypted))
        assertFalse(BackupCrypto.looksLikeBackup(plaintext))
        assertFalse(BackupCrypto.looksLikeBackup(ByteArray(0)))
    }

    @Test
    fun randomSaltAndIvPerEncryption() {
        val a = BackupCrypto.encrypt(plaintext, password)
        val b = BackupCrypto.encrypt(plaintext, password)
        assertFalse(a.contentEquals(b))
        assertArrayEquals(plaintext, BackupCrypto.decrypt(a, password))
        assertArrayEquals(plaintext, BackupCrypto.decrypt(b, password))
    }

    @Test
    fun wrongPasswordThrowsClearException() {
        val encrypted = BackupCrypto.encrypt(plaintext, password)
        assertThrows(BackupDecryptionException::class.java) {
            BackupCrypto.decrypt(encrypted, "wrong-password".toCharArray())
        }
    }

    @Test
    fun tamperedCiphertextOrHeaderFails() {
        val encrypted = BackupCrypto.encrypt(plaintext, password)

        val tamperedBody = encrypted.copyOf()
        tamperedBody[tamperedBody.lastIndex] =
            (tamperedBody[tamperedBody.lastIndex].toInt() xor 1).toByte()
        assertThrows(BackupDecryptionException::class.java) {
            BackupCrypto.decrypt(tamperedBody, password)
        }

        // العبث بالـ salt (داخل الترويسة المحمية كـ AAD)
        val tamperedSalt = encrypted.copyOf()
        tamperedSalt[9] = (tamperedSalt[9].toInt() xor 1).toByte()
        assertThrows(BackupDecryptionException::class.java) {
            BackupCrypto.decrypt(tamperedSalt, password)
        }
    }

    @Test
    fun malformedDataRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupCrypto.decrypt(ByteArray(0), password)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupCrypto.decrypt("not a backup at all, long enough text".toByteArray(), password)
        }
        val encrypted = BackupCrypto.encrypt(plaintext, password)
        assertThrows(IllegalArgumentException::class.java) {
            BackupCrypto.decrypt(encrypted.copyOf(20), password) // مقصوص
        }
        val badVersion = encrypted.copyOf()
        badVersion[4] = 99
        assertThrows(IllegalArgumentException::class.java) {
            BackupCrypto.decrypt(badVersion, password)
        }
        // تكرارات عبثية في الترويسة تُرفض قبل الاشتقاق
        val badIterations = encrypted.copyOf()
        badIterations[5] = 0x7F
        assertThrows(IllegalArgumentException::class.java) {
            BackupCrypto.decrypt(badIterations, password)
        }
    }

    @Test
    fun emptyPasswordRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupCrypto.encrypt(plaintext, CharArray(0))
        }
        val encrypted = BackupCrypto.encrypt(plaintext, password)
        assertThrows(IllegalArgumentException::class.java) {
            BackupCrypto.decrypt(encrypted, CharArray(0))
        }
    }

    @Test
    fun callerPasswordArrayNotMutated() {
        val pw = "secret123".toCharArray()
        val encrypted = BackupCrypto.encrypt(plaintext, pw)
        BackupCrypto.decrypt(encrypted, pw)
        assertEquals("secret123", String(pw))
    }

    /** متجه معروف لـ PBKDF2-HMAC-SHA256 (password/salt, تكرار واحد). */
    @Test
    fun pbkdf2KnownVector() {
        val derived = BackupCrypto.deriveKey(
            "password".toCharArray(), "salt".toByteArray(Charsets.UTF_8), 1, 32
        )
        val hex = derived.joinToString("") { "%02x".format(it) }
        assertEquals(
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            hex
        )
        // 4096 تكراراً
        val derived4096 = BackupCrypto.deriveKey(
            "password".toCharArray(), "salt".toByteArray(Charsets.UTF_8), 4096, 32
        )
        assertEquals(
            "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
            derived4096.joinToString("") { "%02x".format(it) }
        )
    }
}
