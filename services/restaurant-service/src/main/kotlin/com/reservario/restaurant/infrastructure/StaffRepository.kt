package com.reservario.restaurant.infrastructure

import com.reservario.platform.core.error.DomainError
import com.reservario.restaurant.domain.Assignment
import com.reservario.restaurant.domain.ServiceSection
import com.reservario.restaurant.domain.Shift
import com.reservario.restaurant.domain.StaffMember
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.LocalDate
import java.util.UUID

@Repository
class StaffRepository(
    private val jdbc: JdbcClient,
) {
    fun upsertStaff(
        restaurantId: UUID,
        staff: StaffMember,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO staff_member (id, restaurant_id, user_id, display_name, position, status)
                VALUES (:id, :restaurant, :user, :name, :position, :status)
                ON CONFLICT (restaurant_id, user_id) DO UPDATE
                SET display_name = excluded.display_name, position = excluded.position, status = excluded.status
                """.trimIndent(),
            ).param("id", staff.id)
            .param("restaurant", restaurantId)
            .param("user", staff.userId)
            .param("name", staff.displayName)
            .param("position", staff.position)
            .param("status", staff.status)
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
            .query { rs, _ ->
                StaffMember(
                    id = rs.getObject("id", UUID::class.java),
                    userId = rs.getObject("user_id", UUID::class.java),
                    displayName = rs.getString("display_name"),
                    position = rs.getString("position"),
                    status = rs.getString("status"),
                )
            }.list()

    fun requireStaff(
        restaurantId: UUID,
        staffId: UUID,
    ): StaffMember =
        staff(restaurantId, includeInactive = true).firstOrNull { it.id == staffId }
            ?: throw DomainError.NotFound("staff member", staffId.toString())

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
                    WHERE service_section.restaurant_id = excluded.restaurant_id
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
            .sql("SELECT * FROM service_section WHERE restaurant_id = :restaurant ORDER BY name")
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
    ): Int =
        jdbc
            .sql(
                """
                UPDATE shift SET status = 'PUBLISHED'
                WHERE restaurant_id = :restaurant AND business_date = :date AND status = 'PLANNED'
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("date", java.sql.Date.valueOf(date))
            .update()

    fun cancelShift(
        restaurantId: UUID,
        shiftId: UUID,
    ) {
        jdbc
            .sql("UPDATE shift SET status = 'CANCELLED' WHERE id = :id AND restaurant_id = :restaurant")
            .param("id", shiftId)
            .param("restaurant", restaurantId)
            .update()
    }

    fun shifts(
        restaurantId: UUID,
        date: LocalDate,
    ): List<Shift> =
        jdbc
            .sql(
                """
                SELECT s.id, s.staff_id, s.business_date, s.position, s.status,
                       lower(s.period) AS period_start, upper(s.period) AS period_end,
                       m.display_name
                FROM shift s
                JOIN staff_member m ON m.id = s.staff_id
                WHERE s.restaurant_id = :restaurant AND s.business_date = :date
                ORDER BY lower(s.period)
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("date", java.sql.Date.valueOf(date))
            .query { rs, _ ->
                Shift(
                    id = rs.getObject("id", UUID::class.java),
                    staffId = rs.getObject("staff_id", UUID::class.java),
                    staffDisplayName = rs.getString("display_name"),
                    businessDate = rs.getDate("business_date").toLocalDate(),
                    startsAt = rs.getTimestamp("period_start").toInstant(),
                    endsAt = rs.getTimestamp("period_end").toInstant(),
                    position = rs.getString("position"),
                    status = rs.getString("status"),
                )
            }.list()

    fun requireShift(
        restaurantId: UUID,
        shiftId: UUID,
    ): UUID =
        jdbc
            .sql("SELECT staff_id FROM shift WHERE id = :id AND restaurant_id = :restaurant")
            .param("id", shiftId)
            .param("restaurant", restaurantId)
            .query(UUID::class.java)
            .optional()
            .orElseThrow { DomainError.NotFound("shift", shiftId.toString()) }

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
                WHERE a.restaurant_id = :restaurant AND s.business_date = :date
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
}
