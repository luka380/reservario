package com.reservario.notification.application

import com.reservario.notification.domain.NotificationKind
import com.reservario.notification.domain.ReservationSummary
import com.reservario.notification.infrastructure.UpcomingRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Reminds guests about bookings that start soon.
 *
 * Each reservation is claimed before its reminder is rendered, so the job can run as often as
 * it likes and a guest is still reminded once. Running late costs lateness; running twice
 * costs nothing.
 */
@Component
class ReminderJob(
    private val upcoming: UpcomingRepository,
    private val notifications: NotificationService,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
    @Value("\${reservario.reminders.lead-minutes:120}") private val leadMinutes: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${reservario.reminders.interval-ms:300000}")
    fun run() {
        runCatching { sendDue() }
            .onFailure { log.error("reminder sweep failed", it) }
    }

    fun sendDue(): Int =
        transactions.execute { _ ->
            val now = Instant.now(clock)
            val due = upcoming.dueForReminder(now, now.plus(Duration.ofMinutes(leadMinutes)))
            var sent = 0
            due.forEach { reservation ->
                if (!upcoming.claimReminder(reservation.reservationId)) return@forEach
                notifications.deliver(
                    kind = NotificationKind.RESERVATION_REMINDER,
                    restaurantId = reservation.restaurantId,
                    userId = reservation.guestUserId,
                    email = reservation.contactEmail,
                    reservation =
                        ReservationSummary(
                            code = reservation.code,
                            guestName = reservation.contactName,
                            restaurantName = reservation.restaurantName,
                            seatingAt = reservation.seatingAt,
                            partySize = reservation.partySize,
                            tableLabels = reservation.tableLabels,
                        ),
                )
                sent++
            }
            if (sent > 0) log.info("sent {} reminder(s)", sent)
            sent
        } ?: 0
}
