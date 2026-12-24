package com.reservario.ordering.infrastructure

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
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

/** One evening's work, which begins and ends when the restaurant's day does and not at midnight. */
data class BusinessDay(
    val date: LocalDate,
    val start: Instant,
    val end: Instant,
)

/** Business days that follow one another. */
data class ReportPeriod(
    val days: List<BusinessDay>,
) {
    val start: Instant get() = days.first().start
    val end: Instant get() = days.last().end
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
                WITH evening AS (
                    SELECT * FROM unnest(CAST(:dates AS date[]), CAST(:starts AS timestamptz[]), CAST(:ends AS timestamptz[]))
                        AS e(day, starts, ends)
                ), payers AS (
                    SELECT e.day, count(*) AS sessions, sum(s.guest_count) AS guests
                    FROM table_session s
                    JOIN LATERAL (
                        SELECT min(p.created_at) AS at
                        FROM payment p JOIN bill b ON b.id = p.bill_id
                        WHERE b.session_id = s.id
                    ) first ON true
                    JOIN evening e ON first.at >= e.starts AND first.at < e.ends
                    WHERE s.restaurant_id = :restaurant
                    GROUP BY 1
                ), paid AS (
                    SELECT e.day, sum(m.amount) AS revenue
                    FROM (${moneyMoved()}) m JOIN evening e ON m.at >= e.starts AND m.at < e.ends
                    GROUP BY 1
                )
                SELECT coalesce(payers.day, paid.day) AS day, coalesce(sessions, 0) AS sessions,
                       coalesce(guests, 0) AS guests, coalesce(revenue, 0) AS revenue
                FROM payers FULL JOIN paid ON paid.day = payers.day
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("dates", array(period.days) { it.date })
            .param("starts", array(period.days) { it.start })
            .param("ends", array(period.days) { it.end })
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

    /** A PostgreSQL array as text, which the driver passes on without having to know its type. */
    private fun array(
        days: List<BusinessDay>,
        part: (BusinessDay) -> Any,
    ): String = days.joinToString(",", "{", "}") { part(it).toString() }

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

    /**
     * What was sold, at what it was charged before any discount.
     *
     * Counted once its bill is paid, like the rest of the day's money, and on the evening it was.
     */
    fun bestSellers(
        restaurantId: UUID,
        period: ReportPeriod,
        limit: Int,
    ): List<ItemSales> =
        jdbc
            .sql(
                """
                SELECT l.item_name, sum(bl.quantity_share) AS quantity,
                       sum(coalesce(bl.gross, round(bl.quantity_share * (l.unit_price + coalesce(extras.amount, 0)), 2))) AS amount
                FROM bill b
                JOIN table_session s ON s.id = b.session_id
                JOIN bill_line bl ON bl.bill_id = b.id
                JOIN order_line l ON l.id = bl.order_line_id
                LEFT JOIN LATERAL (
                    SELECT sum(price_delta) AS amount FROM order_line_modifier WHERE order_line_id = l.id
                ) extras ON true
                WHERE s.restaurant_id = :restaurant AND b.status = 'SETTLED' AND l.status <> 'VOID'
                  AND b.settled_at >= :start AND b.settled_at < :end
                GROUP BY l.item_name ORDER BY quantity DESC, l.item_name LIMIT :limit
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("start", Timestamp.from(period.start))
            .param("end", Timestamp.from(period.end))
            .param("limit", limit)
            .query { rs, _ -> ItemSales(rs.getString("item_name"), rs.getBigDecimal("quantity"), rs.getBigDecimal("amount")) }
            .list()
}
