package com.reservario.ordering.infrastructure

import com.reservario.ordering.domain.Money
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.ZoneId
import java.util.UUID

/** What the till needs to know about the restaurant it stands in. */
data class House(
    val id: UUID,
    val name: String,
    val timezone: ZoneId,
    val currency: String,
    val addressLine: String?,
    val city: String?,
)

/**
 * The copy of restaurant-service's data kept here.
 *
 * Written only by [HouseConsumer]. A restaurant this service has not heard of yet is treated as
 * an ordinary one in Belgrade, so a till keeps working while the first events are on their way.
 */
@Repository
class HouseReplica(
    private val jdbc: JdbcClient,
) {
    fun house(id: UUID): House =
        jdbc
            .sql("SELECT * FROM rep_restaurant WHERE id = :id")
            .param("id", id)
            .query { rs, _ ->
                House(
                    id = id,
                    name = rs.getString("name"),
                    timezone = ZoneId.of(rs.getString("timezone")),
                    currency = rs.getString("currency"),
                    addressLine = rs.getString("address_line"),
                    city = rs.getString("city"),
                )
            }.optional()
            .orElseGet { House(id, name = "", timezone = DEFAULT_ZONE, currency = Money.DEFAULT_CURRENCY, addressLine = null, city = null) }

    fun save(house: House) {
        jdbc
            .sql(
                """
                INSERT INTO rep_restaurant (id, name, timezone, currency, address_line, city)
                VALUES (:id, :name, :timezone, :currency, :address, :city)
                ON CONFLICT (id) DO UPDATE
                SET name = excluded.name, timezone = excluded.timezone, currency = excluded.currency,
                    address_line = excluded.address_line, city = excluded.city
                """.trimIndent(),
            ).param("id", house.id)
            .param("name", house.name)
            .param("timezone", house.timezone.id)
            .param("currency", house.currency)
            .param("address", house.addressLine)
            .param("city", house.city)
            .update()
    }

    private companion object {
        val DEFAULT_ZONE: ZoneId = ZoneId.of("Europe/Belgrade")
    }
}
