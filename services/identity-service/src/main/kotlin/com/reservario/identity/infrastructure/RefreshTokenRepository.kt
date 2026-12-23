package com.reservario.identity.infrastructure

import com.reservario.identity.domain.RefreshTokenRecord
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.ResultSet
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** Random values handed to people, and the hash under which they are stored. */
object OpaqueTokens {
    private val random = SecureRandom()
    private const val TOKEN_BYTES = 32

    fun generate(): String =
        Base64
            .getUrlEncoder()
            .withoutPadding()
            .encodeToString(ByteArray(TOKEN_BYTES).also(random::nextBytes))

    /** SHA-256 rather than a slow hash: the value is already 256 bits of entropy. */
    fun hash(raw: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
}

@Repository
class RefreshTokenRepository(
    private val jdbc: JdbcClient,
) {
    fun insert(
        id: UUID,
        userId: UUID,
        familyId: UUID,
        rawToken: String,
        expiresAt: Instant,
        userAgent: String?,
        ip: String?,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO refresh_token (id, user_id, family_id, token_hash, expires_at, user_agent, ip)
                VALUES (:id, :user, :family, :hash, :expiresAt, :userAgent, CAST(:ip AS inet))
                """.trimIndent(),
            ).param("id", id)
            .param("user", userId)
            .param("family", familyId)
            .param("hash", OpaqueTokens.hash(rawToken))
            .param("expiresAt", java.sql.Timestamp.from(expiresAt))
            .param("userAgent", userAgent)
            .param("ip", ip)
            .update()
    }

    fun findByRawToken(rawToken: String): RefreshTokenRecord? =
        jdbc
            .sql("SELECT * FROM refresh_token WHERE token_hash = :hash")
            .param("hash", OpaqueTokens.hash(rawToken))
            .query(::mapToken)
            .optional()
            .orElse(null)

    fun find(id: UUID): RefreshTokenRecord? =
        jdbc
            .sql("SELECT * FROM refresh_token WHERE id = :id")
            .param("id", id)
            .query(::mapToken)
            .optional()
            .orElse(null)

    /** Spends the token, and says whether this call was the one that did. */
    fun markUsed(
        id: UUID,
        successorId: UUID,
        attemptId: String?,
        at: Instant,
    ): Boolean =
        jdbc
            .sql(
                """
                UPDATE refresh_token SET used_at = :at, replaced_by = :successor, attempt_hash = :attempt
                WHERE id = :id AND used_at IS NULL
                """.trimIndent(),
            ).param("id", id)
            .param("successor", successorId)
            .param("attempt", attemptId?.let(OpaqueTokens::hash))
            .param("at", java.sql.Timestamp.from(at))
            .update() == 1

    /**
     * Revokes every token descended from one login.
     *
     * Called when a token that was already spent is presented again: either it was stolen,
     * or a client is replaying. Either way the lineage can no longer be trusted.
     */
    fun revokeFamily(
        familyId: UUID,
        reason: String,
        at: Instant,
    ): Int =
        jdbc
            .sql(
                """
                UPDATE refresh_token
                SET revoked_at = :at, revoke_reason = :reason
                WHERE family_id = :family AND revoked_at IS NULL
                """.trimIndent(),
            ).param("family", familyId)
            .param("reason", reason)
            .param("at", java.sql.Timestamp.from(at))
            .update()

    fun revokeAllForUser(
        userId: UUID,
        reason: String,
        at: Instant,
        exceptFamily: UUID? = null,
    ): Int =
        jdbc
            .sql(
                """
                UPDATE refresh_token
                SET revoked_at = :at, revoke_reason = :reason
                WHERE user_id = :user AND revoked_at IS NULL AND family_id IS DISTINCT FROM CAST(:except AS uuid)
                """.trimIndent(),
            ).param("user", userId)
            .param("except", exceptFamily)
            .param("reason", reason)
            .param("at", java.sql.Timestamp.from(at))
            .update()

    fun deleteExpired(before: Instant): Int =
        jdbc
            .sql("DELETE FROM refresh_token WHERE expires_at < :before")
            .param("before", java.sql.Timestamp.from(before))
            .update()

    @Suppress("UNUSED_PARAMETER")
    private fun mapToken(
        rs: ResultSet,
        rowNum: Int,
    ) = RefreshTokenRecord(
        id = rs.getObject("id", UUID::class.java),
        userId = rs.getObject("user_id", UUID::class.java),
        familyId = rs.getObject("family_id", UUID::class.java),
        expiresAt = rs.getTimestamp("expires_at").toInstant(),
        usedAt = rs.getTimestamp("used_at")?.toInstant(),
        revokedAt = rs.getTimestamp("revoked_at")?.toInstant(),
        replacedBy = rs.getObject("replaced_by", UUID::class.java),
        attemptHash = rs.getBytes("attempt_hash")?.toHexString(),
    )
}
