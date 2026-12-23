package com.reservario.identity.infrastructure

import org.springframework.security.crypto.argon2.Argon2PasswordEncoder

/**
 * Argon2id hashing at the OWASP baseline (19 MiB, 2 iterations, 1 lane).
 *
 * Argon2id rather than bcrypt because memory-hardness is what makes GPU cracking
 * expensive, and the pure-JVM implementation means no native library to ship in a
 * container. The previous project compared passwords with String.equals.
 */
class PasswordHasher(
    private val encoder: Argon2PasswordEncoder = defaultEncoder(),
) {
    fun hash(rawPassword: String): String = checkNotNull(encoder.encode(rawPassword)) { "nothing to hash" }

    fun matches(
        rawPassword: String,
        storedHash: String,
    ): Boolean = encoder.matches(rawPassword, storedHash)

    companion object {
        const val ALGORITHM = "argon2id"

        private const val SALT_BYTES = 16
        private const val HASH_BYTES = 32
        private const val PARALLELISM = 1
        private const val MEMORY_KIB = 19_456
        private const val ITERATIONS = 2

        fun defaultEncoder(): Argon2PasswordEncoder = Argon2PasswordEncoder(SALT_BYTES, HASH_BYTES, PARALLELISM, MEMORY_KIB, ITERATIONS)
    }
}
