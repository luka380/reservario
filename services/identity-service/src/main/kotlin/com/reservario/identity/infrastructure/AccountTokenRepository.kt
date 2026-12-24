package com.reservario.identity.infrastructure

import com.reservario.platform.core.id.Uuid7
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** What a link in an email is for. Each kind has a table of its own, so one cannot stand in for the other. */
enum class AccountTokenKind(
    internal val table: String,
) {
    PASSWORD_RESET("password_reset_token"),
    EMAIL_VERIFICATION("email_verification_token"),
}

/** Whose a link that has just been spent was, and the address it was sent to if that is a new one. */
data class SpentVerification(
    val userId: UUID,
    val newEmail: String?,
)

/** Single-use links sent by email. Only their hash is stored, as with refresh tokens. */
@Repository
class AccountTokenRepository(
    private val jdbc: JdbcClient,
) {
    fun insert(
        kind: AccountTokenKind,
        userId: UUID,
        rawToken: String,
        now: Instant,
        expiresAt: Instant,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO ${kind.table} (id, user_id, token_hash, created_at, expires_at)
                VALUES (:id, :user, :hash, :now, :expires)
                """.trimIndent(),
            ).param("id", Uuid7.generate())
            .param("user", userId)
            .param("hash", OpaqueTokens.hash(rawToken))
            .param("now", Timestamp.from(now))
            .param("expires", Timestamp.from(expiresAt))
            .update()
    }

    fun countSince(
        kind: AccountTokenKind,
        userId: UUID,
        since: Instant,
    ): Int =
        jdbc
            .sql("SELECT count(*) FROM ${kind.table} WHERE user_id = :user AND created_at > :since")
            .param("user", userId)
            .param("since", Timestamp.from(since))
            .query(Int::class.java)
            .single()

    /**
     * Spends the link and says whose it was, or null when it was already used, has expired or
     * never existed. One statement, so that a link opened twice at once still works once.
     */
    fun spend(
        kind: AccountTokenKind,
        rawToken: String,
        now: Instant,
    ): UUID? =
        jdbc
            .sql(
                """
                UPDATE ${kind.table} SET used_at = :now
                WHERE token_hash = :hash AND used_at IS NULL AND expires_at > :now
                RETURNING user_id
                """.trimIndent(),
            ).param("hash", OpaqueTokens.hash(rawToken))
            .param("now", Timestamp.from(now))
            .query(UUID::class.java)
            .optional()
            .orElse(null)

    /** The link that is out there now, once it is opened, moves the account to [newEmail]. */
    fun movesTo(
        rawToken: String,
        newEmail: String,
    ) {
        jdbc
            .sql("UPDATE email_verification_token SET new_email = CAST(:email AS citext) WHERE token_hash = :hash")
            .param("email", newEmail)
            .param("hash", OpaqueTokens.hash(rawToken))
            .update()
    }

    fun spendVerification(
        rawToken: String,
        now: Instant,
    ): SpentVerification? =
        spend(AccountTokenKind.EMAIL_VERIFICATION, rawToken, now)?.let { userId ->
            val newEmail =
                jdbc
                    .sql("SELECT new_email FROM email_verification_token WHERE token_hash = :hash")
                    .param("hash", OpaqueTokens.hash(rawToken))
                    .query { rs, _ -> rs.getString("new_email") }
                    .list()
                    .firstOrNull()
            SpentVerification(userId, newEmail)
        }

    /** Makes every link of this kind that is still out there useless. */
    fun spendAllOf(
        kind: AccountTokenKind,
        userId: UUID,
        now: Instant,
    ) {
        jdbc
            .sql("UPDATE ${kind.table} SET used_at = :now WHERE user_id = :user AND used_at IS NULL")
            .param("user", userId)
            .param("now", Timestamp.from(now))
            .update()
    }

    fun deleteExpired(before: Instant): Int =
        AccountTokenKind.entries.sumOf { kind ->
            jdbc
                .sql("DELETE FROM ${kind.table} WHERE expires_at < :before")
                .param("before", Timestamp.from(before))
                .update()
        }
}
