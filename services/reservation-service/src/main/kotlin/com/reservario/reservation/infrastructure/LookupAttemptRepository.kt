package com.reservario.reservation.infrastructure

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant

@Repository
class LookupAttemptRepository(
    private val jdbc: JdbcClient,
) {
    /** Adds one guess at [code] and returns how many there have been since [windowStart]. */
    fun count(
        code: String,
        now: Instant,
        windowStart: Instant,
    ): Int =
        jdbc
            .sql(
                """
                INSERT INTO booking_lookup_attempt AS a (code, attempts, window_started)
                VALUES (:code, 1, :now)
                ON CONFLICT (code) DO UPDATE
                SET attempts = CASE WHEN a.window_started < :windowStart THEN 1 ELSE a.attempts + 1 END,
                    window_started = CASE WHEN a.window_started < :windowStart THEN :now ELSE a.window_started END
                RETURNING attempts
                """.trimIndent(),
            ).param("code", code)
            .param("now", Timestamp.from(now))
            .param("windowStart", Timestamp.from(windowStart))
            .query(Int::class.java)
            .single()

    fun clear(code: String) {
        jdbc.sql("DELETE FROM booking_lookup_attempt WHERE code = :code").param("code", code).update()
    }

    fun purge(before: Instant): Int =
        jdbc
            .sql("DELETE FROM booking_lookup_attempt WHERE window_started < :before")
            .param("before", Timestamp.from(before))
            .update()
}
