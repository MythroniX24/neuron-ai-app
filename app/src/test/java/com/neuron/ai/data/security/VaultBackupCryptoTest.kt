package com.neuron.ai.data.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VaultBackupCryptoTest {

    @Test
    fun `encrypt and decrypt round trip succeeds with same passphrase`() {
        val plain = "Neuron encrypted vault payload test 12345!".toByteArray(Charsets.UTF_8)
        val sealed = VaultCrypto.encrypt(plain, "s3cr3t-pass")
        val opened = VaultCrypto.decrypt(sealed, "s3cr3t-pass")
        assertArrayEquals(plain, opened)
    }

    @Test
    fun `decrypt rejects wrong passphrase or tampered archive`() {
        val plain = "Sensitive notes and flashcards".toByteArray(Charsets.UTF_8)
        val sealed = VaultCrypto.encrypt(plain, "correct-horse")

        assertThrows(IllegalArgumentException::class.java) {
            VaultCrypto.decrypt(sealed, "wrong-horse")
        }

        val badHeader = sealed.copyOf().also { it[0] = 'X'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            VaultCrypto.decrypt(badHeader, "correct-horse")
        }
    }
}
