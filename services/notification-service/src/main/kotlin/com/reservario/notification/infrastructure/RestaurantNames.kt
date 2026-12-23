package com.reservario.notification.infrastructure

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.ZoneId
import java.util.UUID

data class KnownRestaurant(
    val name: String,
    val timezone: ZoneId,
)

/**
 * This service's own copy of restaurant names, kept by consuming their events.
 *
 * An email has to say which restaurant the table is at, and a reservation event does not carry
 * that. Asking restaurant-service would put it on the path of sending mail, so a confirmation
 * would fail because an unrelated service was restarting. A replica costs one table.
 */
@Repository
class RestaurantNames(
    private val jdbc: JdbcClient,
) {
    fun upsert(
        id: UUID,
        name: String,
        timezone: String,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO rep_restaurant (id, name, timezone, updated_at)
                VALUES (:id, :name, :timezone, now())
                ON CONFLICT (id) DO UPDATE
                SET name = excluded.name, timezone = excluded.timezone, updated_at = now()
                """.trimIndent(),
            ).param("id", id)
            .param("name", name)
            .param("timezone", timezone)
            .update()
    }

    /**
     * The restaurant, or something to call it if this service has not seen it yet.
     *
     * Falling back rather than failing: a guest who books at a restaurant whose event has not
     * arrived should still get their confirmation. A slightly generic subject line beats none.
     */
    fun find(id: UUID): KnownRestaurant =
        jdbc
            .sql("SELECT name, timezone FROM rep_restaurant WHERE id = :id")
            .param("id", id)
            .query { rs, _ -> KnownRestaurant(rs.getString("name"), ZoneId.of(rs.getString("timezone"))) }
            .optional()
            .orElse(UNKNOWN)

    private companion object {
        val UNKNOWN = KnownRestaurant("Reservario", ZoneId.of("Europe/Belgrade"))
    }
}
