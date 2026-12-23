package com.reservario.reservation.infrastructure

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.sql.SqlArrays
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.domain.ReservationTable
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Repository
class ReservationRepository(
    private val jdbc: JdbcClient,
) {
    fun insert(reservation: Reservation) {
        jdbc
            .sql(
                """
                INSERT INTO reservation (id, restaurant_id, code, business_date, period, party_size, turn_minutes,
                                         status, source, guest_id, contact_name, contact_phone, contact_email,
                                         occasion, guest_note, staff_note, created_by_user_id, confirmed_at)
                VALUES (:id, :restaurant, :code, :date, tstzrange(:from, :to, '[)'), :party, :turn,
                        :status, :source, :guest, :name, :phone, :email, :occasion, :guestNote, :staffNote,
                        :createdBy, :confirmedAt)
                """.trimIndent(),
            ).param("id", reservation.id)
            .param("restaurant", reservation.restaurantId)
            .param("code", reservation.code)
            .param("date", java.sql.Date.valueOf(reservation.businessDate))
            .param("from", Timestamp.from(reservation.seatingAt))
            .param("to", Timestamp.from(reservation.endsAt))
            .param("party", reservation.partySize)
            .param("turn", reservation.turnMinutes)
            .param("status", reservation.status.name)
            .param("source", reservation.source)
            .param("guest", reservation.guestId)
            .param("name", reservation.contactName)
            .param("phone", reservation.contactPhone)
            .param("email", reservation.contactEmail)
            .param("occasion", reservation.occasion)
            .param("guestNote", reservation.guestNote)
            .param("staffNote", reservation.staffNote)
            .param("createdBy", null as UUID?)
            .param(
                "confirmedAt",
                if (reservation.status == ReservationStatus.CONFIRMED) Timestamp.from(Instant.now()) else null,
            ).update()

        reservation.tables.forEach { table ->
            jdbc
                .sql(
                    """
                    INSERT INTO reservation_table_unit (reservation_id, table_unit_id, table_label, unit_label)
                    VALUES (:reservation, :unit, :tableLabel, :unitLabel)
                    """.trimIndent(),
                ).param("reservation", reservation.id)
                .param("unit", table.unitId)
                .param("tableLabel", table.tableLabel)
                .param("unitLabel", table.unitLabel)
                .update()
        }
    }

    /**
     * Claims the tables.
     *
     * This is where a booking actually succeeds or fails. Two concurrent bookings for the same
     * unit and an overlapping time cannot both commit: the exclusion constraint rejects the
     * loser with SQLSTATE 23P01, which becomes a SLOT_TAKEN the caller can act on rather than
     * a stack trace the guest sees.
     */
    fun occupy(
        occupancyId: UUID,
        restaurantId: UUID,
        unitId: UUID,
        from: Instant,
        to: Instant,
        kind: String,
        reservationId: UUID?,
        reason: String? = null,
        createdBy: UUID? = null,
    ) {
        try {
            jdbc
                .sql(
                    """
                    INSERT INTO table_occupancy (id, restaurant_id, table_unit_id, period, kind, reservation_id, reason, created_by)
                    VALUES (:id, :restaurant, :unit, tstzrange(:from, :to, '[)'), :kind, :reservation, :reason, :by)
                    """.trimIndent(),
                ).param("id", occupancyId)
                .param("restaurant", restaurantId)
                .param("unit", unitId)
                .param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to))
                .param("kind", kind)
                .param("reservation", reservationId)
                .param("reason", reason)
                .param("by", createdBy)
                .update()
        } catch (e: DataIntegrityViolationException) {
            if (isExclusionViolation(e)) throw DomainError.SlotTaken() else throw e
        }
    }

    private fun isExclusionViolation(failure: Throwable): Boolean =
        generateSequence(failure) { it.cause }
            .filterIsInstance<SQLException>()
            .any { it.sqlState == EXCLUSION_VIOLATION }

    fun releaseFor(
        reservationId: UUID,
        at: Instant,
    ): Int =
        jdbc
            .sql(
                """
                UPDATE table_occupancy SET state = 'RELEASED', released_at = :at
                WHERE reservation_id = :id AND state = 'ACTIVE'
                """.trimIndent(),
            ).param("id", reservationId)
            .param("at", Timestamp.from(at))
            .update()

    fun releaseOccupancy(
        restaurantId: UUID,
        occupancyId: UUID,
        at: Instant,
    ): Int =
        jdbc
            .sql(
                """
                UPDATE table_occupancy SET state = 'RELEASED', released_at = :at
                WHERE id = :id AND restaurant_id = :restaurant AND state = 'ACTIVE'
                """.trimIndent(),
            ).param("id", occupancyId)
            .param("restaurant", restaurantId)
            .param("at", Timestamp.from(at))
            .update()

    fun replaceTables(
        reservationId: UUID,
        tables: List<ReservationTable>,
    ) {
        jdbc
            .sql("DELETE FROM reservation_table_unit WHERE reservation_id = :id")
            .param("id", reservationId)
            .update()
        tables.forEach { table ->
            jdbc
                .sql(
                    """
                    INSERT INTO reservation_table_unit (reservation_id, table_unit_id, table_label, unit_label)
                    VALUES (:reservation, :unit, :tableLabel, :unitLabel)
                    """.trimIndent(),
                ).param("reservation", reservationId)
                .param("unit", table.unitId)
                .param("tableLabel", table.tableLabel)
                .param("unitLabel", table.unitLabel)
                .update()
        }
    }

    fun find(id: UUID): Reservation? =
        jdbc
            .sql("SELECT *, lower(period) AS period_start, upper(period) AS period_end FROM reservation WHERE id = :id")
            .param("id", id)
            .query(::map)
            .optional()
            .orElse(null)
            ?.let { it.copy(tables = tablesOf(it.id)) }

    fun findByCode(code: String): Reservation? =
        jdbc
            .sql("SELECT *, lower(period) AS period_start, upper(period) AS period_end FROM reservation WHERE code = :code")
            .param("code", code)
            .query(::map)
            .optional()
            .orElse(null)
            ?.let { it.copy(tables = tablesOf(it.id)) }

    fun require(id: UUID): Reservation = find(id) ?: throw DomainError.NotFound("reservation", id.toString())

    fun listByDay(
        restaurantId: UUID,
        date: LocalDate,
        status: ReservationStatus?,
    ): List<Reservation> {
        val found =
            jdbc
                .sql(
                    """
                    SELECT *, lower(period) AS period_start, upper(period) AS period_end
                    FROM reservation
                    WHERE restaurant_id = :restaurant AND business_date = :date
                      AND (CAST(:status AS text) IS NULL OR status = CAST(:status AS text))
                    ORDER BY lower(period), code
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .param("date", java.sql.Date.valueOf(date))
                .param("status", status?.name)
                .query(::map)
                .list()
        val tables = tablesOfMany(found.map { it.id })
        return found.map { it.copy(tables = tables[it.id].orEmpty()) }
    }

    fun listForGuestUser(
        userId: UUID,
        limit: Int,
    ): List<Reservation> {
        val found =
            jdbc
                .sql(
                    """
                    SELECT r.*, lower(r.period) AS period_start, upper(r.period) AS period_end
                    FROM reservation r
                    JOIN guest g ON g.id = r.guest_id
                    WHERE g.user_id = :user
                    ORDER BY lower(r.period) DESC
                    LIMIT :limit
                    """.trimIndent(),
                ).param("user", userId)
                .param("limit", limit)
                .query(::map)
                .list()
        val tables = tablesOfMany(found.map { it.id })
        return found.map { it.copy(tables = tables[it.id].orEmpty()) }
    }

    fun updateStatus(
        id: UUID,
        status: ReservationStatus,
        at: Instant,
        reason: String? = null,
        by: UUID? = null,
    ) {
        jdbc
            .sql(
                """
                UPDATE reservation
                SET status = :status,
                    seated_at = CASE WHEN :status = 'SEATED' THEN :at ELSE seated_at END,
                    completed_at = CASE WHEN :status = 'COMPLETED' THEN :at ELSE completed_at END,
                    cancelled_at = CASE WHEN :status IN ('CANCELLED', 'NO_SHOW') THEN :at ELSE cancelled_at END,
                    cancel_reason = coalesce(:reason, cancel_reason),
                    cancelled_by = coalesce(:by, cancelled_by),
                    updated_at = now(), version = version + 1
                WHERE id = :id
                """.trimIndent(),
            ).param("id", id)
            .param("status", status.name)
            .param("at", Timestamp.from(at))
            .param("reason", reason)
            .param("by", by)
            .update()
    }

    fun reschedule(
        id: UUID,
        seatingAt: Instant,
        endsAt: Instant,
        partySize: Int,
        turnMinutes: Int,
        guestNote: String?,
        staffNote: String?,
        expectedVersion: Int,
    ) {
        val updated =
            jdbc
                .sql(
                    """
                    UPDATE reservation
                    SET period = tstzrange(:from, :to, '[)'), party_size = :party, turn_minutes = :turn,
                        guest_note = coalesce(:guestNote, guest_note), staff_note = coalesce(:staffNote, staff_note),
                        updated_at = now(), version = version + 1
                    WHERE id = :id AND version = :expectedVersion
                    """.trimIndent(),
                ).param("id", id)
                .param("from", Timestamp.from(seatingAt))
                .param("to", Timestamp.from(endsAt))
                .param("party", partySize)
                .param("turn", turnMinutes)
                .param("guestNote", guestNote)
                .param("staffNote", staffNote)
                .param("expectedVersion", expectedVersion)
                .update()
        if (updated == 0) {
            throw DomainError.StaleVersion(expectedVersion, require(id).version)
        }
    }

    fun occupancyFor(reservationId: UUID): List<UUID> =
        jdbc
            .sql("SELECT id FROM table_occupancy WHERE reservation_id = :id AND state = 'ACTIVE'")
            .param("id", reservationId)
            .query(UUID::class.java)
            .list()
            .filterNotNull()

    private fun tablesOf(reservationId: UUID): List<ReservationTable> =
        jdbc
            .sql("SELECT * FROM reservation_table_unit WHERE reservation_id = :id ORDER BY table_label, unit_label")
            .param("id", reservationId)
            .query { rs, _ ->
                ReservationTable(
                    unitId = rs.getObject("table_unit_id", UUID::class.java),
                    tableLabel = rs.getString("table_label"),
                    unitLabel = rs.getString("unit_label"),
                )
            }.list()

    private fun tablesOfMany(ids: List<UUID>): Map<UUID, List<ReservationTable>> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            jdbc
                .sql("SELECT * FROM reservation_table_unit WHERE reservation_id = ANY(CAST(:ids AS uuid[])) ORDER BY table_label")
                .param("ids", SqlArrays.uuids(ids))
                .query { rs, _ ->
                    rs.getObject("reservation_id", UUID::class.java) to
                        ReservationTable(
                            unitId = rs.getObject("table_unit_id", UUID::class.java),
                            tableLabel = rs.getString("table_label"),
                            unitLabel = rs.getString("unit_label"),
                        )
                }.list()
                .groupBy({ it.first }, { it.second })
        }

    @Suppress("UNUSED_PARAMETER")
    private fun map(
        rs: ResultSet,
        rowNum: Int,
    ) = Reservation(
        id = rs.getObject("id", UUID::class.java),
        restaurantId = rs.getObject("restaurant_id", UUID::class.java),
        code = rs.getString("code"),
        businessDate = rs.getDate("business_date").toLocalDate(),
        seatingAt = rs.getTimestamp("period_start").toInstant(),
        endsAt = rs.getTimestamp("period_end").toInstant(),
        partySize = rs.getInt("party_size"),
        turnMinutes = rs.getInt("turn_minutes"),
        status = ReservationStatus.valueOf(rs.getString("status")),
        source = rs.getString("source"),
        guestId = rs.getObject("guest_id", UUID::class.java),
        contactName = rs.getString("contact_name"),
        contactPhone = rs.getString("contact_phone"),
        contactEmail = rs.getString("contact_email"),
        occasion = rs.getString("occasion"),
        guestNote = rs.getString("guest_note"),
        staffNote = rs.getString("staff_note"),
        version = rs.getInt("version"),
    )

    private companion object {
        const val EXCLUSION_VIOLATION = "23P01"
    }
}
