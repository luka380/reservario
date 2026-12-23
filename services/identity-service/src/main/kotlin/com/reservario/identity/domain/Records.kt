package com.reservario.identity.domain

import java.time.Instant
import java.util.UUID

enum class UserStatus { ACTIVE, LOCKED, DISABLED }

enum class ScopeType { GLOBAL, RESTAURANT }

data class UserAccount(
    val id: UUID,
    val email: String,
    val displayName: String,
    val phone: String? = null,
    val status: UserStatus = UserStatus.ACTIVE,
    val emailVerified: Boolean = false,
    val failedAttempts: Int = 0,
    val lockedUntil: Instant? = null,
    val lastLoginAt: Instant? = null,
)

/** One role held at one scope. A user typically has several. */
data class RoleAssignment(
    val roleKey: String,
    val scopeType: ScopeType,
    val scopeId: UUID?,
    val expiresAt: Instant? = null,
) {
    fun isActive(now: Instant): Boolean = expiresAt == null || now.isBefore(expiresAt)
}

/**
 * A refresh token as stored: the raw value is never persisted, only its SHA-256.
 *
 * [familyId] ties every token descended from one login together, so presenting a spent
 * token can revoke the whole lineage rather than just that one value.
 */
data class RefreshTokenRecord(
    val id: UUID,
    val userId: UUID,
    val familyId: UUID,
    val expiresAt: Instant,
    val usedAt: Instant? = null,
    val revokedAt: Instant? = null,
    val replacedBy: UUID? = null,
    /** Hash of the id the client gave the refresh that spent this token, in hex. */
    val attemptHash: String? = null,
) {
    fun wasSpentBy(attempt: String): Boolean = usedAt != null && revokedAt == null && attemptHash == attempt
}

data class SigningKeyRecord(
    val kid: String,
    val publicKeyPem: String,
    val privateKeyEncrypted: ByteArray,
    val active: Boolean,
    val retiresAt: Instant? = null,
    val createdAt: Instant? = null,
) {
    override fun equals(other: Any?): Boolean = other is SigningKeyRecord && other.kid == kid

    override fun hashCode(): Int = kid.hashCode()
}
