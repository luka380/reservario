package com.reservario.identity.infrastructure

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PasswordHasherTest {
    private val hasher = PasswordHasher()

    @Test
    fun `a password verifies against its own hash`() {
        val hash = hasher.hash("kajmak2026sir")

        assertTrue(hasher.matches("kajmak2026sir", hash))
    }

    @Test
    fun `the same password hashes differently every time`() {
        assertNotEquals(hasher.hash("kajmak2026sir"), hasher.hash("kajmak2026sir"))
    }

    @Test
    fun `both hashes of the same password still verify`() {
        assertTrue(hasher.matches("kajmak2026sir", hasher.hash("kajmak2026sir")))
        assertTrue(hasher.matches("kajmak2026sir", hasher.hash("kajmak2026sir")))
    }

    @Test
    fun `a wrong password does not verify`() {
        assertFalse(hasher.matches("pogresna2026", hasher.hash("kajmak2026sir")))
    }

    @Test
    fun `the hash records the argon2id algorithm and its parameters`() {
        val hash = hasher.hash("kajmak2026sir")

        assertTrue(hash.startsWith("\$argon2id\$"), "unexpected hash format: ${hash.take(20)}")
        assertTrue(hash.contains("m=19456"), "memory cost should be recorded in the hash")
    }

    @Test
    fun `a password with Serbian characters round-trips`() {
        assertTrue(hasher.matches("šljivovica7čaša", hasher.hash("šljivovica7čaša")))
    }
}
