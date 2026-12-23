package com.reservario.ordering.infrastructure

import com.reservario.ordering.domain.Money
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.sql.SqlArrays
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

    /**
     * The tables a request names, called what the restaurant calls them.
     *
     * [labels] are what the caller said they are called, used only for a restaurant whose floor
     * plan has not arrived here yet.
     */
    fun tables(
        restaurantId: UUID,
        unitIds: List<UUID>,
        labels: List<String>,
    ): List<SessionTable> {
        val wanted = unitIds.distinct()
        if (!knowsFloorPlan(restaurantId)) {
            return wanted.map { id -> SessionTable(id, labels.getOrElse(unitIds.indexOf(id)) { "?" }) }
        }
        val known =
            jdbc
                .sql(
                    """
                    SELECT id, label FROM rep_table_unit
                    WHERE restaurant_id = :restaurant AND status = 'ACTIVE' AND id = ANY(CAST(:ids AS uuid[]))
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .param("ids", SqlArrays.uuids(wanted))
                .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getString("label") }
                .list()
                .toMap()
        return wanted.map { id ->
            SessionTable(id, known[id] ?: throw DomainError.Invalid("tableUnitIds", "Neki od stolova ne postoje u ovom restoranu"))
        }
    }

    private fun knowsFloorPlan(restaurantId: UUID): Boolean =
        jdbc
            .sql("SELECT EXISTS (SELECT 1 FROM rep_table_unit WHERE restaurant_id = :restaurant)")
            .param("restaurant", restaurantId)
            .query(Boolean::class.java)
            .single()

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

    fun saveTable(
        restaurantId: UUID,
        tableId: UUID,
        units: List<SessionTable>,
    ) {
        retireTable(tableId)
        units.forEach { unit ->
            jdbc
                .sql(
                    """
                    INSERT INTO rep_table_unit (id, table_id, restaurant_id, label, status)
                    VALUES (:id, :table, :restaurant, :label, 'ACTIVE')
                    ON CONFLICT (id) DO UPDATE SET label = excluded.label, status = 'ACTIVE'
                    """.trimIndent(),
                ).param("id", unit.unitId)
                .param("table", tableId)
                .param("restaurant", restaurantId)
                .param("label", unit.label)
                .update()
        }
    }

    fun retireTable(tableId: UUID) {
        jdbc.sql("UPDATE rep_table_unit SET status = 'RETIRED' WHERE table_id = :id").param("id", tableId).update()
    }

    private companion object {
        val DEFAULT_ZONE: ZoneId = ZoneId.of("Europe/Belgrade")
    }
}
