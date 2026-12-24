package com.reservario.restaurant.infrastructure

import com.reservario.platform.core.error.DomainError
import com.reservario.restaurant.domain.Assignment
import com.reservario.restaurant.domain.ServiceSection
import com.reservario.restaurant.domain.Shift
import com.reservario.restaurant.domain.StaffMember
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Repository
class StaffRepository(
    private val jdbc: JdbcClient,
) {
    /** Adds somebody, or brings back somebody who worked here before under the row they had. */
    fun addStaff(
        restaurantId: UUID,
        staff: StaffMember,
    ): UUID =
        jdbc
            .sql(
                """
                INSERT INTO staff_member (id, restaurant_id, user_id, display_name, position, hired_at)
                VALUES (:id, :restaurant, :user, :name, :position, current_date)
                ON CONFLICT (restaurant_id, user_id) DO UPDATE
                SET display_name = excluded.display_name, position = excluded.position,
                    status = 'ACTIVE', ended_at = NULL,
                    hired_at = CASE WHEN staff_member.status = 'ACTIVE' THEN staff_member.hired_at ELSE current_date END
                RETURNING id
                """.trimIndent(),
            ).param("id", staff.id)
            .param("restaurant", restaurantId)
            .param("user", staff.userId)
            .param("name", staff.displayName)
            .param("position", staff.position)
            .query(UUID::class.java)
            .single()

    /** Changes what somebody is called and does. Who they are does not change. */
    fun updateStaff(
        restaurantId: UUID,
        staff: StaffMember,
    ): Boolean =
        jdbc
            .sql(
                """
                UPDATE staff_member SET display_name = :name, position = :position
                WHERE id = :id AND restaurant_id = :restaurant AND status = 'ACTIVE'
                """.trimIndent(),
            ).param("id", staff.id)
            .param("restaurant", restaurantId)
            .param("name", staff.displayName)
            .param("position", staff.position)
            .update() > 0

    /** Wherever this person works. */
    fun rename(
        userId: UUID,
        displayName: String,
    ) {
        jdbc
            .sql("UPDATE staff_member SET display_name = :name WHERE user_id = :user")
            .param("name", displayName)
            .param("user", userId)
            .update()
    }

    fun deactivate(
        restaurantId: UUID,
        staffId: UUID,
    ) {
        jdbc
            .sql("UPDATE staff_member SET status = 'INACTIVE', ended_at = current_date WHERE id = :id AND restaurant_id = :restaurant")
            .param("id", staffId)
            .param("restaurant", restaurantId)
            .update()
    }

    fun staff(
        restaurantId: UUID,
        includeInactive: Boolean,
    ): List<StaffMember> =
        jdbc
            .sql(
                """
                SELECT * FROM staff_member
                WHERE restaurant_id = :restaurant AND (:includeInactive OR status = 'ACTIVE')
                ORDER BY display_name
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("includeInactive", includeInactive)
            .query(::mapStaff)
            .list()

    fun requireStaff(
        restaurantId: UUID,
        staffId: UUID,
    ): StaffMember =
        jdbc
            .sql("SELECT * FROM staff_member WHERE id = :id AND restaurant_id = :restaurant")
            .param("id", staffId)
            .param("restaurant", restaurantId)
            .query(::mapStaff)
            .optional()
            .orElseThrow { DomainError.NotFound("staff member", staffId.toString()) }

    fun findByUser(
        restaurantId: UUID,
        userId: UUID,
    ): StaffMember? =
        jdbc
            .sql("SELECT * FROM staff_member WHERE user_id = :user AND restaurant_id = :restaurant")
            .param("user", userId)
            .param("restaurant", restaurantId)
            .query(::mapStaff)
            .optional()
            .orElse(null)

    @Suppress("UNUSED_PARAMETER")
    private fun mapStaff(
        rs: ResultSet,
        rowNum: Int,
    ) = StaffMember(
        id = rs.getObject("id", UUID::class.java),
        userId = rs.getObject("user_id", UUID::class.java),
        displayName = rs.getString("display_name"),
        position = rs.getString("position"),
        status = rs.getString("status"),
    )

    fun upsertSection(
        restaurantId: UUID,
        section: ServiceSection,
    ) {
        val written =
            jdbc
                .sql(
                    """
                    INSERT INTO service_section (id, restaurant_id, name, color)
                    VALUES (:id, :restaurant, :name, :color)
                    ON CONFLICT (id) DO UPDATE SET name = excluded.name, color = excluded.color
                    WHERE service_section.restaurant_id = excluded.restaurant_id AND service_section.status = 'ACTIVE'
                    """.trimIndent(),
                ).param("id", section.id)
                .param("restaurant", restaurantId)
                .param("name", section.name)
                .param("color", section.color)
                .update()
        // Nothing written means the id exists and belongs to another restaurant.
        if (written == 0) throw DomainError.NotFound("section", section.id.toString())
        jdbc.sql("DELETE FROM service_section_table WHERE section_id = :id").param("id", section.id).update()
        section.tableIds.forEach { tableId ->
            jdbc
                .sql("INSERT INTO service_section_table (section_id, table_id) VALUES (:s, :t)")
                .param("s", section.id)
                .param("t", tableId)
                .update()
        }
    }

    fun retireSection(
        restaurantId: UUID,
        id: UUID,
    ): Boolean =
        jdbc
            .sql("UPDATE service_section SET status = 'RETIRED' WHERE id = :id AND restaurant_id = :restaurant AND status = 'ACTIVE'")
            .param("id", id)
            .param("restaurant", restaurantId)
            .update() > 0

    fun sections(restaurantId: UUID): List<ServiceSection> {
        val tables =
            jdbc
                .sql(
                    """
                    SELECT st.section_id, st.table_id FROM service_section_table st
                    JOIN service_section s ON s.id = st.section_id
                    WHERE s.restaurant_id = :restaurant
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .query { rs, _ -> rs.getObject("section_id", UUID::class.java) to rs.getObject("table_id", UUID::class.java) }
                .list()
                .groupBy({ it.first }, { it.second })

        return jdbc
            .sql("SELECT * FROM service_section WHERE restaurant_id = :restaurant AND status = 'ACTIVE' ORDER BY name")
            .param("restaurant", restaurantId)
            .query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                ServiceSection(id, rs.getString("name"), rs.getString("color"), tables[id].orEmpty())
            }.list()
    }

    fun insertShift(
        restaurantId: UUID,
        shift: Shift,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO shift (id, restaurant_id, staff_id, business_date, period, position, status)
                VALUES (:id, :restaurant, :staff, :date, tstzrange(:from, :to, '[)'), :position, :status)
                """.trimIndent(),
            ).param("id", shift.id)
            .param("restaurant", restaurantId)
            .param("staff", shift.staffId)
            .param("date", java.sql.Date.valueOf(shift.businessDate))
            .param("from", Timestamp.from(shift.startsAt))
            .param("to", Timestamp.from(shift.endsAt))
            .param("position", shift.position)
            .param("status", shift.status)
            .update()
    }

    fun publishShifts(
        restaurantId: UUID,
        date: LocalDate,
    ): List<Shift> =
        jdbc
            .sql(
                """
                UPDATE shift s SET status = 'PUBLISHED'
                FROM staff_member m
                WHERE m.id = s.staff_id AND s.restaurant_id = :restaurant AND s.business_date = :date
                  AND s.status = 'PLANNED'
                RETURNING $SHIFT_COLUMNS
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("date", java.sql.Date.valueOf(date))
            .query(::mapShift)
            .list()

    /** Cancels a shift and lets go of whatever it covered. */
    fun cancelShift(shiftId: UUID) {
        jdbc.sql("UPDATE shift SET status = 'CANCELLED' WHERE id = :id").param("id", shiftId).update()
        jdbc
            .sql("UPDATE staff_assignment SET status = 'CANCELLED' WHERE shift_id = :id AND status = 'ACTIVE'")
            .param("id", shiftId)
            .update()
    }

    fun shifts(
        restaurantId: UUID,
        date: LocalDate,
    ): List<Shift> =
        jdbc
            .sql(
                """
                SELECT $SHIFT_COLUMNS FROM shift s JOIN staff_member m ON m.id = s.staff_id
                WHERE s.restaurant_id = :restaurant AND s.business_date = :date
                ORDER BY lower(s.period), m.display_name
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("date", java.sql.Date.valueOf(date))
            .query(::mapShift)
            .list()

    fun publishedShiftsOf(
        staffId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): List<Shift> =
        jdbc
            .sql(
                """
                SELECT $SHIFT_COLUMNS FROM shift s JOIN staff_member m ON m.id = s.staff_id
                WHERE s.staff_id = :staff AND s.status = 'PUBLISHED' AND s.business_date BETWEEN :from AND :to
                ORDER BY lower(s.period)
                """.trimIndent(),
            ).param("staff", staffId)
            .param("from", java.sql.Date.valueOf(from))
            .param("to", java.sql.Date.valueOf(to))
            .query(::mapShift)
            .list()

    /** What somebody was still going to work. */
    fun shiftsStartingAfter(
        staffId: UUID,
        moment: Instant,
    ): List<Shift> =
        jdbc
            .sql(
                """
                SELECT $SHIFT_COLUMNS FROM shift s JOIN staff_member m ON m.id = s.staff_id
                WHERE s.staff_id = :staff AND s.status <> 'CANCELLED' AND lower(s.period) > :moment
                ORDER BY lower(s.period)
                """.trimIndent(),
            ).param("staff", staffId)
            .param("moment", Timestamp.from(moment))
            .query(::mapShift)
            .list()

    fun requireShift(
        restaurantId: UUID,
        shiftId: UUID,
    ): Shift =
        jdbc
            .sql(
                """
                SELECT $SHIFT_COLUMNS FROM shift s JOIN staff_member m ON m.id = s.staff_id
                WHERE s.id = :id AND s.restaurant_id = :restaurant
                """.trimIndent(),
            ).param("id", shiftId)
            .param("restaurant", restaurantId)
            .query(::mapShift)
            .optional()
            .orElseThrow { DomainError.NotFound("shift", shiftId.toString()) }

    @Suppress("UNUSED_PARAMETER")
    private fun mapShift(
        rs: ResultSet,
        rowNum: Int,
    ) = Shift(
        id = rs.getObject("id", UUID::class.java),
        staffId = rs.getObject("staff_id", UUID::class.java),
        staffUserId = rs.getObject("user_id", UUID::class.java),
        staffDisplayName = rs.getString("display_name"),
        businessDate = rs.getDate("business_date").toLocalDate(),
        startsAt = rs.getTimestamp("period_start").toInstant(),
        endsAt = rs.getTimestamp("period_end").toInstant(),
        position = rs.getString("position"),
        status = rs.getString("status"),
    )

    fun insertAssignment(
        restaurantId: UUID,
        assignment: Assignment,
        createdBy: UUID,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO staff_assignment (id, restaurant_id, shift_id, scope_type, scope_id, period, created_by)
                VALUES (:id, :restaurant, :shift, :scopeType, :scopeId, tstzrange(:from, :to, '[)'), :by)
                """.trimIndent(),
            ).param("id", assignment.id)
            .param("restaurant", restaurantId)
            .param("shift", assignment.shiftId)
            .param("scopeType", assignment.scopeType)
            .param("scopeId", assignment.scopeId)
            .param("from", Timestamp.from(assignment.from))
            .param("to", Timestamp.from(assignment.to))
            .param("by", createdBy)
            .update()
    }

    fun assignments(
        restaurantId: UUID,
        date: LocalDate,
    ): List<Assignment> =
        jdbc
            .sql(
                """
                SELECT a.id, a.shift_id, a.scope_type, a.scope_id,
                       lower(a.period) AS period_start, upper(a.period) AS period_end
                FROM staff_assignment a
                JOIN shift s ON s.id = a.shift_id
                WHERE a.restaurant_id = :restaurant AND s.business_date = :date AND a.status = 'ACTIVE'
                ORDER BY lower(a.period)
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("date", java.sql.Date.valueOf(date))
            .query { rs, _ ->
                Assignment(
                    id = rs.getObject("id", UUID::class.java),
                    shiftId = rs.getObject("shift_id", UUID::class.java),
                    scopeType = rs.getString("scope_type"),
                    scopeId = rs.getObject("scope_id", UUID::class.java),
                    from = rs.getTimestamp("period_start").toInstant(),
                    to = rs.getTimestamp("period_end").toInstant(),
                )
            }.list()

    /** Takes an assignment back and says what it was, or null when there is none. */
    fun cancelAssignment(
        restaurantId: UUID,
        id: UUID,
    ): Assignment? =
        jdbc
            .sql(
                """
                UPDATE staff_assignment SET status = 'CANCELLED'
                WHERE id = :id AND restaurant_id = :restaurant AND status = 'ACTIVE'
                RETURNING id, shift_id, scope_type, scope_id, lower(period) AS period_start, upper(period) AS period_end
                """.trimIndent(),
            ).param("id", id)
            .param("restaurant", restaurantId)
            .query { rs, _ ->
                Assignment(
                    id = rs.getObject("id", UUID::class.java),
                    shiftId = rs.getObject("shift_id", UUID::class.java),
                    scopeType = rs.getString("scope_type"),
                    scopeId = rs.getObject("scope_id", UUID::class.java),
                    from = rs.getTimestamp("period_start").toInstant(),
                    to = rs.getTimestamp("period_end").toInstant(),
                )
            }.optional()
            .orElse(null)

    private companion object {
        const val SHIFT_COLUMNS =
            "s.id, s.staff_id, s.business_date, s.position, s.status, " +
                "lower(s.period) AS period_start, upper(s.period) AS period_end, m.display_name, m.user_id"
    }
}
