package com.reservario.ordering.infrastructure

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class DayTakings(
    val date: LocalDate,
    val sessions: Int,
    val guests: Int,
    val revenue: BigDecimal,
)

data class MethodTakings(
    val method: String,
    val amount: BigDecimal,
)

data class ItemSales(
    val itemName: String,
    val quantity: BigDecimal,
    val amount: BigDecimal,
)

/** Whole days by the restaurant's own clock. */
data class ReportPeriod(
    val from: LocalDate,
    val to: LocalDate,
    val zone: ZoneId,
) {
    val start: Instant get() = from.atStartOfDay(zone).toInstant()
    val end: Instant get() = to.plusDays(1).atStartOfDay(zone).toInstant()
}

@Repository
class ReportRepository(
    private val jdbc: JdbcClient,
) {
    /** Guests count once they start to pay, or what each of them spent would come out too low. */
    fun days(
        restaurantId: UUID,
        period: ReportPeriod,
    ): List<DayTakings> =
        jdbc
            .sql(
                """
                WITH payers AS (
                    SELECT (first.at AT TIME ZONE :zone)::date AS day, count(*) AS sessions, sum(s.guest_count) AS guests
                    FROM table_session s
                    JOIN LATERAL (
                        SELECT min(p.created_at) AS at
                        FROM payment p JOIN bill b ON b.id = p.bill_id
                        WHERE b.session_id = s.id
                    ) first ON first.at >= :start AND first.at < :end
                    WHERE s.restaurant_id = :restaurant
                    GROUP BY 1
                ), paid AS (
                    SELECT (m.at AT TIME ZONE :zone)::date AS day, sum(m.amount) AS revenue
                    FROM (${moneyMoved()}) m
                    GROUP BY 1
                )
                SELECT coalesce(payers.day, paid.day) AS day, coalesce(sessions, 0) AS sessions,
                       coalesce(guests, 0) AS guests, coalesce(revenue, 0) AS revenue
                FROM payers FULL JOIN paid ON paid.day = payers.day
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("zone", period.zone.id)
            .param("start", Timestamp.from(period.start))
            .param("end", Timestamp.from(period.end))
            .query { rs, _ ->
                DayTakings(
                    date = rs.getDate("day").toLocalDate(),
                    sessions = rs.getInt("sessions"),
                    guests = rs.getInt("guests"),
                    revenue = rs.getBigDecimal("revenue"),
                )
            }.list()

    fun methods(
        restaurantId: UUID,
        period: ReportPeriod,
    ): List<MethodTakings> =
        jdbc
            .sql(
                """
                SELECT m.method, sum(m.amount) AS amount
                FROM (${moneyMoved()}) m
                GROUP BY m.method ORDER BY amount DESC
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("start", Timestamp.from(period.start))
            .param("end", Timestamp.from(period.end))
            .query { rs, _ -> MethodTakings(rs.getString("method"), rs.getBigDecimal("amount")) }
            .list()

    /** Taken and given back, each on the day it happened, so a day adds up to what is in the drawer. */
    private fun moneyMoved(): String =
        """
        SELECT p.method, p.amount, p.created_at AS at
        FROM payment p JOIN bill b ON b.id = p.bill_id JOIN table_session s ON s.id = b.session_id
        WHERE s.restaurant_id = :restaurant AND p.status = 'CAPTURED' AND p.created_at >= :start AND p.created_at < :end
        UNION ALL
        SELECT p.method, -r.amount, r.created_at
        FROM refund r JOIN payment p ON p.id = r.payment_id JOIN bill b ON b.id = p.bill_id
             JOIN table_session s ON s.id = b.session_id
        WHERE s.restaurant_id = :restaurant AND r.created_at >= :start AND r.created_at < :end
        """.trimIndent()

    /** What was ordered, at what it was charged before any discount. */
    fun bestSellers(
        restaurantId: UUID,
        period: ReportPeriod,
        limit: Int,
    ): List<ItemSales> =
        jdbc
            .sql(
                """
                SELECT l.item_name, sum(l.quantity) AS quantity,
                       round(sum(l.quantity * (l.unit_price + coalesce(extras.amount, 0))), 2) AS amount
                FROM order_line l
                JOIN pos_order o ON o.id = l.order_id
                JOIN table_session s ON s.id = o.session_id
                LEFT JOIN LATERAL (
                    SELECT sum(price_delta) AS amount FROM order_line_modifier WHERE order_line_id = l.id
                ) extras ON true
                WHERE s.restaurant_id = :restaurant AND l.status <> 'VOID'
                  AND s.opened_at >= :start AND s.opened_at < :end
                GROUP BY l.item_name ORDER BY quantity DESC, l.item_name LIMIT :limit
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("start", Timestamp.from(period.start))
            .param("end", Timestamp.from(period.end))
            .param("limit", limit)
            .query { rs, _ -> ItemSales(rs.getString("item_name"), rs.getBigDecimal("quantity"), rs.getBigDecimal("amount")) }
            .list()
}
