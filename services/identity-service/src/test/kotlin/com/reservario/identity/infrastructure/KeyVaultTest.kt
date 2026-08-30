package com.reservario.identity.infrastructure

import javax.crypto.AEADBadTagException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyVaultTest {
    private val vault = KeyVault("a-secret-long-enough-for-aes-256-keys")

    @Test
    fun `a sealed value opens back to the original`() {
        val secret = "the private key".toByteArray()

        assertContentEquals(secret, vault.open(vault.seal(secret)))
    }

    @Test
    fun `sealing the same value twice produces different ciphertext`() {
        val secret = "the private key".toByteArray()

        assertFalse(vault.seal(secret).contentEquals(vault.seal(secret)), "the nonce must vary")
    }

    @Test
    fun `a different secret cannot open the value`() {
        val sealed = vault.seal("the private key".toByteArray())
        val other = KeyVault("a-completely-different-secret-of-length")

        assertFailsWith<AEADBadTagException> { other.open(sealed) }
    }

    @Test
    fun `tampering with the ciphertext is detected`() {
        val sealed = vault.seal("the private key".toByteArray())
        sealed[sealed.size - 1] = (sealed[sealed.size - 1] + 1).toByte()

        assertFailsWith<AEADBadTagException> { vault.open(sealed) }
    }

    @Test
    fun `a short secret is refused at construction`() {
        val failure = assertFailsWith<IllegalArgumentException> { KeyVault("too-short") }

        assertTrue(failure.message!!.contains("at least"))
    }
}
