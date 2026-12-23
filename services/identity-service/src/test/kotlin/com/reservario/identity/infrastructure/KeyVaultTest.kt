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

    /** Long enough to pass the length check, and known to anyone who can read this repository. */
    @Test
    fun `a placeholder secret is refused however long it is`() {
        listOf(
            "replace-me-with-the-output-of-openssl-rand",
            "CHANGE_ME_CHANGE_ME_CHANGE_ME_CHANGE_ME",
            "local-dev-something-something-not-for-prod",
        ).forEach { placeholder ->
            val failure = assertFailsWith<IllegalArgumentException>(placeholder) { KeyVault(placeholder) }
            assertTrue(failure.message!!.contains("KEY_ENCRYPTION_SECRET"))
            assertFalse(failure.message!!.contains(placeholder), "a startup log is no place for a secret")
        }
    }

    @Test
    fun `a missing secret says how to make one`() {
        val failure = assertFailsWith<IllegalArgumentException> { KeyVault("") }

        assertTrue(failure.message!!.contains("openssl rand"))
    }

    @Test
    fun `a short secret is refused at construction`() {
        val failure = assertFailsWith<IllegalArgumentException> { KeyVault("too-short") }

        assertTrue(failure.message!!.contains("at least"))
    }
}
