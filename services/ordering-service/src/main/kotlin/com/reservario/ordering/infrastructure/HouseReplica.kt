package com.reservario.ordering.infrastructure

import com.reservario.ordering.domain.Money
import com.reservario.platform.core.time.DayHours
import com.reservario.platform.core.time.RestaurantClock
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Date
import java.sql.Timestamp
import java.time.LocalDate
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
    val taxNumber: String? = null,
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
                    taxNumber = rs.getString("tax_number"),
                )
            }.optional()
            .orElseGet { House(id, name = "", timezone = DEFAULT_ZONE, currency = Money.DEFAULT_CURRENCY, addressLine = null, city = null) }

    fun save(house: House) {
        jdbc
            .sql(
                """
                INSERT INTO rep_restaurant (id, name, timezone, currency, address_line, city, tax_number)
                VALUES (:id, :name, :timezone, :currency, :address, :city, :taxNumber)
                ON CONFLICT (id) DO UPDATE
                SET name = excluded.name, timezone = excluded.timezone, currency = excluded.currency,
                    address_line = excluded.address_line, city = excluded.city, tax_number = excluded.tax_number
                """.trimIndent(),
            ).param("id", house.id)
            .param("name", house.name)
            .param("timezone", house.timezone.id)
            .param("currency", house.currency)
            .param("address", house.addressLine)
            .param("city", house.city)
            .param("taxNumber", house.taxNumber)
            .update()
    }

    fun saveHours(
        restaurantId: UUID,
        date: LocalDate,
        hours: DayHours,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO rep_business_day (restaurant_id, business_date, opens_at, closes_at)
                VALUES (:restaurant, :date, :opens, :closes)
                ON CONFLICT (restaurant_id, business_date) DO UPDATE
                SET opens_at = excluded.opens_at, closes_at = excluded.closes_at
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("date", Date.valueOf(date))
            .param("opens", hours.opensAt?.let(Timestamp::from))
            .param("closes", hours.closesAt?.let(Timestamp::from))
            .update()
    }

    /** Each business day from [from] to [to], with the moments it began and ended. */
    fun businessDays(
        restaurantId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): ReportPeriod {
        val clock = RestaurantClock(house(restaurantId).timezone)
        val hours = hoursBetween(restaurantId, from.minusDays(1), to.plusDays(1))
        val starts = from.datesUntil(to.plusDays(2)).map { it to clock.startOfBusiness(it, hours::get) }.toList()
        return ReportPeriod(starts.zipWithNext { (date, start), (_, end) -> BusinessDay(date, start, end) })
    }

    private fun hoursBetween(
        restaurantId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): Map<LocalDate, DayHours> =
        jdbc
            .sql(
                """
                SELECT business_date, opens_at, closes_at FROM rep_business_day
                WHERE restaurant_id = :restaurant AND business_date BETWEEN :from AND :to
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("from", Date.valueOf(from))
            .param("to", Date.valueOf(to))
            .query { rs, _ ->
                rs.getDate("business_date").toLocalDate() to
                    DayHours(rs.getTimestamp("opens_at")?.toInstant(), rs.getTimestamp("closes_at")?.toInstant())
            }.list()
            .toMap()

    private companion object {
        val DEFAULT_ZONE: ZoneId = ZoneId.of("Europe/Belgrade")
    }
}
