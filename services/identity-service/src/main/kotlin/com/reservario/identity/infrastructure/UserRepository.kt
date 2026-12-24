package com.reservario.identity.infrastructure

import com.reservario.identity.domain.UserAccount
import com.reservario.identity.domain.UserStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

data class Guesses(
    val failures: Int,
    val lastFailure: Instant?,
)

@Repository
class UserRepository(
    private val jdbc: JdbcClient,
) {
    fun insert(
        user: UserAccount,
        passwordHash: String,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO user_account (id, email, phone, display_name)
                VALUES (:id, :email, :phone, :displayName)
                """.trimIndent(),
            ).param("id", user.id)
            .param("email", user.email)
            .param("phone", user.phone)
            .param("displayName", user.displayName)
            .update()

        jdbc
            .sql("INSERT INTO credential (user_id, algorithm, password_hash) VALUES (:id, :algorithm, :hash)")
            .param("id", user.id)
            .param("algorithm", PasswordHasher.ALGORITHM)
            .param("hash", passwordHash)
            .update()
    }

    fun findByEmail(email: String): UserAccount? =
        jdbc
            .sql("SELECT * FROM user_account WHERE email = :email")
            .param("email", email)
            .query(::mapUser)
            .optional()
            .orElse(null)

    fun findById(id: UUID): UserAccount? =
        jdbc
            .sql("SELECT * FROM user_account WHERE id = :id")
            .param("id", id)
            .query(::mapUser)
            .optional()
            .orElse(null)

    fun findAll(ids: Collection<UUID>): List<UserAccount> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            jdbc
                .sql("SELECT * FROM user_account WHERE id IN (:ids) ORDER BY display_name")
                .param("ids", ids)
                .query(::mapUser)
                .list()
        }

    /** Makes requests about one account take turns, for as long as this transaction lasts. */
    fun lock(id: UUID) {
        jdbc
            .sql("SELECT id FROM user_account WHERE id = :id FOR UPDATE")
            .param("id", id)
            .query(UUID::class.java)
            .optional()
    }

    fun setPassword(
        userId: UUID,
        passwordHash: String,
    ) {
        jdbc
            .sql(
                """
                UPDATE credential SET algorithm = :algorithm, password_hash = :hash, updated_at = now()
                WHERE user_id = :id
                """.trimIndent(),
            ).param("id", userId)
            .param("algorithm", PasswordHasher.ALGORITHM)
            .param("hash", passwordHash)
            .update()
    }

    fun markEmailVerified(userId: UUID) {
        jdbc
            .sql("UPDATE user_account SET email_verified = true, updated_at = now() WHERE id = :id")
            .param("id", userId)
            .update()
    }

    fun setDetails(
        userId: UUID,
        displayName: String,
        phone: String?,
    ) {
        jdbc
            .sql("UPDATE user_account SET display_name = :name, phone = :phone, updated_at = now(), version = version + 1 WHERE id = :id")
            .param("id", userId)
            .param("name", displayName)
            .param("phone", phone)
            .update()
    }

    /** To an address whose owner has just opened the link sent there. */
    fun moveTo(
        userId: UUID,
        email: String,
    ) {
        jdbc
            .sql(
                """
                UPDATE user_account
                SET email = CAST(:email AS citext), email_verified = true, updated_at = now(), version = version + 1
                WHERE id = :id
                """.trimIndent(),
            ).param("id", userId)
            .param("email", email)
            .update()
    }

    /**
     * What went wrong at an account, from one address, since it last went right there.
     *
     * The same whether or not the account exists. A new password wipes the slate clean.
     */
    fun guessesAt(
        email: String,
        ip: String?,
        since: Instant,
    ): Guesses =
        jdbc
            .sql(
                """
                WITH here AS (
                    SELECT succeeded, attempted_at FROM login_attempt
                    WHERE email = CAST(:email AS citext) AND ip IS NOT DISTINCT FROM CAST(:ip AS inet) AND attempted_at > :since
                )
                SELECT count(*) AS failures, max(attempted_at) AS last_failure FROM here
                WHERE NOT succeeded
                  AND attempted_at > coalesce((SELECT max(attempted_at) FROM here WHERE succeeded), '-infinity')
                  AND attempted_at > coalesce(
                      (SELECT c.updated_at FROM credential c JOIN user_account u ON u.id = c.user_id WHERE u.email = CAST(:email AS citext)),
                      '-infinity')
                """.trimIndent(),
            ).param("email", email)
            .param("ip", ip)
            .param("since", java.sql.Timestamp.from(since))
            .query { rs, _ -> Guesses(rs.getInt("failures"), rs.getTimestamp("last_failure")?.toInstant()) }
            .single()

    fun deleteAttempts(before: Instant): Int =
        jdbc
            .sql("DELETE FROM login_attempt WHERE attempted_at < :before")
            .param("before", java.sql.Timestamp.from(before))
            .update()

    fun passwordHashOf(userId: UUID): String? =
        jdbc
            .sql("SELECT password_hash FROM credential WHERE user_id = :id")
            .param("id", userId)
            .query(String::class.java)
            .optional()
            .orElse(null)

    fun existsByEmail(email: String): Boolean =
        jdbc
            .sql("SELECT count(*) FROM user_account WHERE email = :email")
            .param("email", email)
            .query(Int::class.java)
            .single() > 0

    fun recordSuccessfulLogin(
        userId: UUID,
        at: Instant,
    ) {
        jdbc
            .sql(
                """
                UPDATE user_account
                SET last_login_at = :at, updated_at = now()
                WHERE id = :id
                """.trimIndent(),
            ).param("id", userId)
            .param("at", java.sql.Timestamp.from(at))
            .update()
    }

    fun recordAttempt(
        email: String,
        succeeded: Boolean,
        ip: String?,
        userAgent: String?,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO login_attempt (id, email, succeeded, ip, user_agent)
                VALUES (:id, :email, :succeeded, CAST(:ip AS inet), :userAgent)
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("email", email)
            .param("succeeded", succeeded)
            .param("ip", ip)
            .param("userAgent", userAgent)
            .update()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun mapUser(
        rs: ResultSet,
        rowNum: Int,
    ) = UserAccount(
        id = rs.getObject("id", UUID::class.java),
        email = rs.getString("email"),
        displayName = rs.getString("display_name"),
        phone = rs.getString("phone"),
        status = UserStatus.valueOf(rs.getString("status")),
        emailVerified = rs.getBoolean("email_verified"),
        lastLoginAt = rs.getTimestamp("last_login_at")?.toInstant(),
    )
}
