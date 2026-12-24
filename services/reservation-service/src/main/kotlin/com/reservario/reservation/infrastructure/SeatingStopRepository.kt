package com.reservario.reservation.infrastructure

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** Restaurants that are just being closed for good. */
@Repository
class SeatingStopRepository(
    private val jdbc: JdbcClient,
) {
    fun put(
        restaurantId: UUID,
        until: Instant,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO seating_stop (restaurant_id, until) VALUES (:restaurant, :until)
                ON CONFLICT (restaurant_id) DO UPDATE SET until = excluded.until
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("until", Timestamp.from(until))
            .update()
    }

    fun isStopped(
        restaurantId: UUID,
        now: Instant,
    ): Boolean =
        jdbc
            .sql("SELECT EXISTS (SELECT 1 FROM seating_stop WHERE restaurant_id = :restaurant AND until > :now)")
            .param("restaurant", restaurantId)
            .param("now", Timestamp.from(now))
            .query(Boolean::class.java)
            .single()
}
