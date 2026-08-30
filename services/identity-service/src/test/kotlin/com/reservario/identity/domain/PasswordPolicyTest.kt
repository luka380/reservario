package com.reservario.identity.domain

import com.reservario.platform.core.error.DomainError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PasswordPolicyTest {
    @Test
    fun `accepts a reasonable password`() {
        PasswordPolicy.validate("kajmak2026sir")
    }

    @Test
    fun `accepts a password with Serbian characters`() {
        PasswordPolicy.validate("šljivovica7čaša")
    }

    @Test
    fun `rejects a short password`() {
        val error = assertFailsWith<DomainError.Invalid> { PasswordPolicy.validate("kratka1") }

        assertEquals("password", error.metadata.getValue("field"))
    }

    @Test
    fun `rejects a password with no digit`() {
        assertFailsWith<DomainError.Invalid> { PasswordPolicy.validate("samoslovabezbroja") }
    }

    @Test
    fun `rejects a password with no letter`() {
        assertFailsWith<DomainError.Invalid> { PasswordPolicy.validate("12345678901234") }
    }

    @Test
    fun `rejects an obvious password regardless of case`() {
        assertFailsWith<DomainError.Invalid> { PasswordPolicy.validate("PASSW0RD") }
    }

    @Test
    fun `rejects an absurdly long password before it reaches the hasher`() {
        assertFailsWith<DomainError.Invalid> { PasswordPolicy.validate("a1".repeat(500)) }
    }
}
