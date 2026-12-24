package com.reservario.reservation.infrastructure

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.core.sql.SqlArrays
import com.reservario.reservation.domain.Arrival
import com.reservario.reservation.domain.Reservation
import com.reservario.reservation.domain.ReservationStatus
import com.reservario.reservation.domain.ReservationTable
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class ReleasedBlock(
    val unitId: UUID,
    val from: Instant,
    val to: Instant,
)

/** One table taken for one stretch of time, and on whose account. */
data class Occupancy(
    val restaurantId: UUID,
    val unitId: UUID,
    val from: Instant,
    val to: Instant,
    val kind: String,
    val reservationId: UUID? = null,
    val reason: String? = null,
    val createdBy: UUID? = null,
    val id: UUID = Uuid7.generate(),
)

/** A party at a table, and how long the table is theirs. */
data class Stay(
    val occupancyId: UUID,
    val restaurantId: UUID,
    val unitId: UUID,
    val until: Instant,
)

@Repository
class ReservationRepository(
    private val jdbc: JdbcClient,
) {
    fun markTableReady(
        id: UUID,
        at: Instant,
    ) {
        jdbc
            .sql("UPDATE reservation SET table_ready_at = :at, version = version + 1 WHERE id = :id")
            .param("id", id)
            .param("at", Timestamp.from(at))
            .update()
    }

    fun insert(reservation: Reservation) {
        jdbc
            .sql(
                """
                INSERT INTO reservation (id, restaurant_id, code, business_date, period, party_size, turn_minutes,
                                         status, source, guest_id, contact_name, contact_phone, contact_email,
                                         occasion, guest_note, staff_note, created_by_user_id, confirmed_at, language)
                VALUES (:id, :restaurant, :code, :date, tstzrange(:from, :to, '[)'), :party, :turn,
                        :status, :source, :guest, :name, :phone, :email, :occasion, :guestNote, :staffNote,
                        :createdBy, :confirmedAt, :language)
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
            .param("language", reservation.language)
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
     * Claims the tables, all or none. This is where a booking succeeds or fails: of two that
     * overlap, `ex_no_double_booking` lets one through, and the other becomes SLOT_TAKEN.
     *
     * ON CONFLICT is not there to look away. With a plain INSERT two claims to one table are both
     * written before either is checked, and then each waits for the other until PostgreSQL ends one
     * as a deadlock. With it the second waits for the first, and adds nothing. For the same reason
     * several tables are always taken in the same order.
     */
    fun occupy(claims: List<Occupancy>) = claims.sortedBy { it.unitId }.forEach(::occupyOne)

    private fun occupyOne(claim: Occupancy) {
        val added =
            jdbc
                .sql(
                    """
                    INSERT INTO table_occupancy (id, restaurant_id, table_unit_id, period, kind, reservation_id,
                                                 reason, created_by)
                    VALUES (:id, :restaurant, :unit, tstzrange(:from, :to, '[)'), :kind, :reservation, :reason, :by)
                    ON CONFLICT ON CONSTRAINT ex_no_double_booking DO NOTHING
                    """.trimIndent(),
                ).param("id", claim.id)
                .param("restaurant", claim.restaurantId)
                .param("unit", claim.unitId)
                .param("from", Timestamp.from(claim.from))
                .param("to", Timestamp.from(claim.to))
                .param("kind", claim.kind)
                .param("reservation", claim.reservationId)
                .param("reason", claim.reason)
                .param("by", claim.createdBy)
                .update()
        if (added == 0) throw DomainError.SlotTaken()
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

    /**
     * Puts a blocked table back into service, and says what was released.
     *
     * Only a block. The id of a booking's occupancy would otherwise free the table and leave the
     * booking believing it still had one.
     */
    fun releaseBlock(
        restaurantId: UUID,
        occupancyId: UUID,
        at: Instant,
    ): ReleasedBlock? =
        jdbc
            .sql(
                """
                UPDATE table_occupancy SET state = 'RELEASED', released_at = :at
                WHERE id = :id AND restaurant_id = :restaurant AND state = 'ACTIVE' AND kind IN ('BLOCK', 'MAINTENANCE')
                RETURNING table_unit_id, lower(period) AS from_at, upper(period) AS to_at
                """.trimIndent(),
            ).param("id", occupancyId)
            .param("restaurant", restaurantId)
            .param("at", Timestamp.from(at))
            .query { rs, _ ->
                ReleasedBlock(
                    unitId = rs.getObject("table_unit_id", UUID::class.java),
                    from = rs.getTimestamp("from_at").toInstant(),
                    to = rs.getTimestamp("to_at").toInstant(),
                )
            }.optional()
            .orElse(null)

    /**
     * Gives a party the tables of its booking for another period, starting now.
     *
     * Refused by the same constraint when somebody is still sitting there.
     */
    fun takeEarly(
        reservationId: UUID,
        from: Instant,
        to: Instant,
    ) {
        try {
            jdbc
                .sql(
                    """
                    UPDATE table_occupancy SET period = tstzrange(:from, :to, '[)')
                    WHERE reservation_id = :id AND state = 'ACTIVE'
                    """.trimIndent(),
                ).param("id", reservationId)
                .param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to))
                .update()
        } catch (e: DataIntegrityViolationException) {
            if (isExclusionViolation(e)) throw DomainError.SlotTaken() else throw e
        }
    }

    /**
     * When a table is next taken, looking from [from] as far as [until]. Null when it is free
     * all that time, and no later than [from] when it is taken already.
     */
    fun nextOccupied(
        unitId: UUID,
        from: Instant,
        until: Instant,
    ): Instant? =
        jdbc
            .sql(
                """
                SELECT lower(period) AS taken_from FROM table_occupancy
                WHERE table_unit_id = :unit AND state = 'ACTIVE' AND period && tstzrange(:from, :until, '[)')
                ORDER BY lower(period) LIMIT 1
                """.trimIndent(),
            ).param("unit", unitId)
            .param("from", Timestamp.from(from))
            .param("until", Timestamp.from(until))
            .query { rs, _ -> rs.getTimestamp("taken_from").toInstant() }
            .optional()
            .orElse(null)

    /** Until when a booking's tables are its own, which moves when the party comes early or stays late. */
    fun heldUntil(reservationId: UUID): Instant? =
        jdbc
            .sql("SELECT max(upper(period)) AS until_at FROM table_occupancy WHERE reservation_id = :id AND state = 'ACTIVE'")
            .param("id", reservationId)
            .query { rs, _ -> rs.getTimestamp("until_at") }
            .list()
            .firstOrNull()
            ?.toInstant()

    /** Tables people are sitting at whose time is up by [endingBy]. */
    fun overstaying(
        endingBy: Instant,
        satDownAfter: Instant,
    ): List<Stay> =
        jdbc
            .sql(
                """
                SELECT o.id, o.restaurant_id, o.table_unit_id, upper(o.period) AS until_at
                FROM table_occupancy o
                JOIN reservation r ON r.id = o.reservation_id
                WHERE o.state = 'ACTIVE'
                  AND r.status = 'SEATED'
                  AND upper(o.period) <= :endingBy AND lower(o.period) > :satDownAfter
                """.trimIndent(),
            ).param("endingBy", Timestamp.from(endingBy))
            .param("satDownAfter", Timestamp.from(satDownAfter))
            .query { rs, _ ->
                Stay(
                    occupancyId = rs.getObject("id", UUID::class.java),
                    restaurantId = rs.getObject("restaurant_id", UUID::class.java),
                    unitId = rs.getObject("table_unit_id", UUID::class.java),
                    until = rs.getTimestamp("until_at").toInstant(),
                )
            }.list()

    /** Holds a table for longer. False when somebody took it in the meantime, or the party left. */
    fun extend(
        occupancyId: UUID,
        until: Instant,
    ): Boolean =
        try {
            jdbc
                .sql(
                    """
                    UPDATE table_occupancy SET period = tstzrange(lower(period), :until, '[)')
                    WHERE id = :id AND state = 'ACTIVE' AND upper(period) < :until
                    """.trimIndent(),
                ).param("id", occupancyId)
                .param("until", Timestamp.from(until))
                .update() > 0
        } catch (_: DataIntegrityViolationException) {
            false
        } catch (_: PessimisticLockingFailureException) {
            // Somebody is taking the table at this very moment. A minute from now it is clear who has it.
            false
        }

    /** Who is due between two moments, for the kitchen's pace. */
    fun arrivals(
        restaurantId: UUID,
        from: Instant,
        to: Instant,
        except: UUID? = null,
    ): List<Arrival> =
        jdbc
            .sql(
                """
                SELECT lower(period) AS seating_at, party_size FROM reservation
                WHERE restaurant_id = :restaurant
                  AND status IN ('REQUESTED', 'CONFIRMED', 'SEATED', 'COMPLETED')
                  AND period && tstzrange(:from, :to, '[)')
                  AND lower(period) >= :from AND lower(period) < :to
                  AND id IS DISTINCT FROM CAST(:except AS uuid)
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("from", Timestamp.from(from))
            .param("to", Timestamp.from(to))
            .param("except", except)
            .query { rs, _ -> Arrival(rs.getTimestamp("seating_at").toInstant(), rs.getInt("party_size")) }
            .list()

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
            .sql("$SELECT WHERE r.id = :id")
            .param("id", id)
            .query(::map)
            .optional()
            .orElse(null)
            ?.let { it.copy(tables = tablesOf(it.id)) }

    fun findByCode(code: String): Reservation? =
        jdbc
            .sql("$SELECT WHERE r.code = :code")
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
                    $SELECT
                    WHERE r.restaurant_id = :restaurant AND r.business_date = :date
                      AND (CAST(:status AS text) IS NULL OR r.status = CAST(:status AS text))
                    ORDER BY lower(r.period), r.code
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .param("date", java.sql.Date.valueOf(date))
                .param("status", status?.name)
                .query(::map)
                .list()
        val tables = tablesOfMany(found.map { it.id })
        return found.map { it.copy(tables = tables[it.id].orEmpty()) }
    }

    fun confirmedAt(restaurantId: UUID): List<Reservation> =
        jdbc
            .sql("$SELECT WHERE r.restaurant_id = :restaurant AND r.status = 'CONFIRMED' ORDER BY lower(r.period)")
            .param("restaurant", restaurantId)
            .query(::map)
            .list()

    /** What the tables are called where a party is sitting. */
    fun tablesSeatedAt(restaurantId: UUID): List<String> =
        jdbc
            .sql(
                """
                SELECT DISTINCT t.table_label FROM reservation r
                JOIN reservation_table_unit t ON t.reservation_id = r.id
                WHERE r.restaurant_id = :restaurant AND r.status = 'SEATED'
                ORDER BY t.table_label
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .query { rs, _ -> rs.getString("table_label") }
            .list()

    fun listForGuestUser(
        userId: UUID,
        limit: Int,
    ): List<Reservation> {
        val found =
            jdbc
                .sql(
                    """
                    $SELECT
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
                    cancelled_at = CASE WHEN :status IN ('CANCELLED', 'NO_SHOW') THEN CAST(:at AS timestamptz) END,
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
        businessDate: LocalDate,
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
                    SET business_date = :date, period = tstzrange(:from, :to, '[)'),
                        party_size = :party, turn_minutes = :turn,
                        guest_note = coalesce(:guestNote, guest_note), staff_note = coalesce(:staffNote, staff_note),
                        updated_at = now(), version = version + 1
                    WHERE id = :id AND version = :expectedVersion
                    """.trimIndent(),
                ).param("id", id)
                .param("date", java.sql.Date.valueOf(businessDate))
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
        language = rs.getString("language"),
        tableReadyAt = rs.getTimestamp("table_ready_at")?.toInstant(),
        cancelReason = rs.getString("cancel_reason"),
        seatedAt = rs.getTimestamp("seated_at")?.toInstant(),
        heldUntil = rs.getTimestamp("held_until")?.toInstant(),
    )

    private companion object {
        const val EXCLUSION_VIOLATION = "23P01"

        const val SELECT = """
            SELECT r.*, lower(r.period) AS period_start, upper(r.period) AS period_end,
                   (SELECT max(upper(o.period)) FROM table_occupancy o
                    WHERE o.reservation_id = r.id AND o.state = 'ACTIVE') AS held_until
            FROM reservation r"""
    }
}
