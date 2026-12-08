package com.neuron.ai.data.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class VaultBackupCryptoTest {

    @Test
    fun `encrypt nrv2 is opaque and decrypts cleanly with correct passphrase`() {
        val plain = "Neuron ultra-encrypted vault payload 2026!".toByteArray(Charsets.UTF_8)
        val sealed1 = VaultCrypto.encrypt(plain, "ultra-s3cr3t-pass")
        val sealed2 = VaultCrypto.encrypt(plain, "ultra-s3cr3t-pass")

        // Header must be NRV2 and random padding + nonces must yield distinct ciphertexts
        assertEquals("NRV2", sealed1.copyOfRange(0, 4).toString(Charsets.US_ASCII))
        assertFalse(sealed1.contentEquals(sealed2))

        val opened = VaultCrypto.decrypt(sealed1, "ultra-s3cr3t-pass")
        assertArrayEquals(plain, opened)
    }

    @Test
    fun `decrypt rejects wrong passphrase or bit-flipped nrv2 archive`() {
        val plain = "Sensitive chats and memories".toByteArray(Charsets.UTF_8)
        val sealed = VaultCrypto.encrypt(plain, "correct-horse-battery")

        assertThrows(IllegalArgumentException::class.java) {
            VaultCrypto.decrypt(sealed, "wrong-horse-battery")
        }

        val tampered = sealed.copyOf().also { it[sealed.lastIndex] = (it[sealed.lastIndex].toInt() xor 0xFF).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            VaultCrypto.decrypt(tampered, "correct-horse-battery")
        }

        val badHeader = sealed.copyOf().also { it[0] = 'X'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            VaultCrypto.decrypt(badHeader, "correct-horse-battery")
        }
    }
}
