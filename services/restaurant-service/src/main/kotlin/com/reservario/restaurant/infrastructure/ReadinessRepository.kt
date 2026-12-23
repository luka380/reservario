package com.reservario.restaurant.infrastructure

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

/** Whether a restaurant has what a guest would need to book. */
@Repository
class ReadinessRepository(
    private val jdbc: JdbcClient,
) {
    fun hasTables(restaurantId: UUID): Boolean =
        exists("SELECT EXISTS (SELECT 1 FROM dining_table WHERE restaurant_id = :restaurant AND status = 'ACTIVE')", restaurantId)

    fun opensOnSomeDay(restaurantId: UUID): Boolean =
        exists(
            """
            SELECT EXISTS (
                SELECT 1 FROM business_day
                WHERE restaurant_id = :restaurant AND status = 'OPEN' AND business_date >= current_date
            )
            """.trimIndent(),
            restaurantId,
        )

    private fun exists(
        sql: String,
        restaurantId: UUID,
    ): Boolean =
        jdbc
            .sql(sql)
            .param("restaurant", restaurantId)
            .query(Boolean::class.java)
            .single()
}
