package com.reservario.identity.infrastructure

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Seals signing keys at rest with AES-256-GCM.
 *
 * A database dump alone must not yield the key that mints access tokens; the unsealing
 * secret lives in the environment, not in the database. GCM rather than CBC because it
 * authenticates as well as encrypts, so a tampered ciphertext fails loudly.
 */
class KeyVault(
    secret: String,
) {
    private val key =
        SecretKeySpec(
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(secret.toByteArray()),
            "AES",
        )
    private val random = SecureRandom()

    init {
        require(secret.length >= MIN_SECRET_LENGTH) {
            "KEY_ENCRYPTION_SECRET must be at least $MIN_SECRET_LENGTH characters, was ${secret.length}. $HOW_TO_MAKE_ONE"
        }
        require(!PLACEHOLDER.containsMatchIn(secret)) {
            "KEY_ENCRYPTION_SECRET is still a placeholder. $HOW_TO_MAKE_ONE"
        }
    }

    fun seal(plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher =
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            }
        return nonce + cipher.doFinal(plaintext)
    }

    fun open(sealed: ByteArray): ByteArray {
        require(sealed.size > NONCE_BYTES) { "sealed value is too short to contain a nonce" }
        val nonce = sealed.copyOfRange(0, NONCE_BYTES)
        val cipher =
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            }
        return cipher.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
        const val MIN_SECRET_LENGTH = 32
        const val HOW_TO_MAKE_ONE = "Generate one with: openssl rand -hex 32"

        /** Values from examples and from this repository's own history: known to everyone, so not secret. */
        val PLACEHOLDER = Regex("(replace|change)[-_ ]?me|not[-_ ]for[-_ ]prod", RegexOption.IGNORE_CASE)
    }
}
