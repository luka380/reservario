package com.reservario.notification.infrastructure

import com.reservario.notification.domain.Language
import com.reservario.notification.domain.ReservationSummary
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class UpcomingReservation(
    val reservationId: UUID,
    val restaurantId: UUID,
    val restaurantName: String,
    val guestUserId: UUID?,
    val contactName: String,
    val contactEmail: String?,
    val code: String,
    val seatingAt: Instant,
    val partySize: Int,
    val tableLabels: List<String>,
    val status: String,
    val language: Language = Language.SERBIAN,
) {
    /** The booking's own page. */
    val path: String get() = "/rezervacija/$code"

    fun summary(timezone: ZoneId) =
        ReservationSummary(
            code = code,
            guestName = contactName,
            restaurantName = restaurantName,
            seatingAt = seatingAt,
            partySize = partySize,
            tableLabels = tableLabels,
            timezone = timezone,
        )
}

/**
 * Just enough of each booking to send a reminder about it.
 *
 * Kept from the event stream rather than fetched from reservation-service when the job runs:
 * a reminder that fails because another service is briefly down is a reminder the guest never
 * gets, and the job runs while nobody is watching.
 */
@Repository
class UpcomingRepository(
    private val jdbc: JdbcClient,
) {
    fun upsert(reservation: UpcomingReservation) {
        // Moved to another time, it is worth another reminder.
        jdbc
            .sql(
                """
                DELETE FROM reminder_sent r USING upcoming_reservation u
                WHERE r.reservation_id = :id AND u.reservation_id = :id AND u.seating_at <> :seatingAt
                """.trimIndent(),
            ).param("id", reservation.reservationId)
            .param("seatingAt", Timestamp.from(reservation.seatingAt))
            .update()
        jdbc
            .sql(
                """
                INSERT INTO upcoming_reservation (reservation_id, restaurant_id, restaurant_name, guest_user_id,
                                                  contact_name, contact_email, code, seating_at, party_size,
                                                  table_labels, status, language)
                VALUES (:id, :restaurant, :restaurantName, :user, :name, :email, :code, :seatingAt, :party,
                        :labels, :status, :language)
                ON CONFLICT (reservation_id) DO UPDATE
                SET seating_at = excluded.seating_at, party_size = excluded.party_size,
                    table_labels = excluded.table_labels, status = excluded.status,
                    contact_email = excluded.contact_email, contact_name = excluded.contact_name,
                    restaurant_name = excluded.restaurant_name
                """.trimIndent(),
            ).param("id", reservation.reservationId)
            .param("restaurant", reservation.restaurantId)
            .param("restaurantName", reservation.restaurantName)
            .param("user", reservation.guestUserId)
            .param("name", reservation.contactName)
            .param("email", reservation.contactEmail)
            .param("code", reservation.code)
            .param("seatingAt", Timestamp.from(reservation.seatingAt))
            .param("party", reservation.partySize)
            .param("labels", reservation.tableLabels.joinToString(","))
            .param("status", reservation.status)
            .param("language", reservation.language.code)
            .update()
    }

    fun find(reservationId: UUID): UpcomingReservation? =
        jdbc
            .sql("SELECT * FROM upcoming_reservation WHERE reservation_id = :id")
            .param("id", reservationId)
            .query(::map)
            .optional()
            .orElse(null)

    /** Confirmed bookings starting inside the window that have not been reminded yet. */
    fun dueForReminder(
        from: Instant,
        to: Instant,
    ): List<UpcomingReservation> =
        jdbc
            .sql(
                """
                SELECT u.* FROM upcoming_reservation u
                LEFT JOIN reminder_sent r ON r.reservation_id = u.reservation_id
                WHERE u.status = 'CONFIRMED'
                  AND u.seating_at BETWEEN :from AND :to
                  AND r.reservation_id IS NULL
                ORDER BY u.seating_at
                """.trimIndent(),
            ).param("from", Timestamp.from(from))
            .param("to", Timestamp.from(to))
            .query(::map)
            .list()

    /** Returns true the first time only, so a reminder is sent once however often the job runs. */
    fun claimReminder(reservationId: UUID): Boolean =
        jdbc
            .sql("INSERT INTO reminder_sent (reservation_id) VALUES (:id) ON CONFLICT DO NOTHING")
            .param("id", reservationId)
            .update() > 0

    @Suppress("UNUSED_PARAMETER")
    private fun map(
        rs: ResultSet,
        row: Int,
    ) = UpcomingReservation(
        reservationId = rs.getObject("reservation_id", UUID::class.java),
        restaurantId = rs.getObject("restaurant_id", UUID::class.java),
        restaurantName = rs.getString("restaurant_name").orEmpty(),
        guestUserId = rs.getObject("guest_user_id", UUID::class.java),
        contactName = rs.getString("contact_name"),
        contactEmail = rs.getString("contact_email"),
        code = rs.getString("code"),
        seatingAt = rs.getTimestamp("seating_at").toInstant(),
        partySize = rs.getInt("party_size"),
        tableLabels = rs.getString("table_labels").split(",").filter(String::isNotBlank),
        status = rs.getString("status"),
        language = Language.of(rs.getString("language")),
    )
}
