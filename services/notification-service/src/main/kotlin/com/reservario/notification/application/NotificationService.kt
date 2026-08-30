package com.reservario.notification.application

import com.reservario.notification.domain.NotificationKind
import com.reservario.notification.domain.ReservationSummary
import com.reservario.notification.domain.Templates
import com.reservario.notification.infrastructure.EmailRepository
import com.reservario.notification.infrastructure.NotificationRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Delivers a message by whatever routes the recipient has.
 *
 * A guest with an account gets an in-app notification; a guest who only left a phone number
 * and an address gets an email; a guest who left neither gets nothing, and that is not an
 * error — a host taking a walk-in has no way to reach them afterwards.
 */
@Service
class NotificationService(
    private val notifications: NotificationRepository,
    private val emails: EmailRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun deliver(
        kind: NotificationKind,
        restaurantId: UUID?,
        userId: UUID?,
        email: String?,
        reservation: ReservationSummary,
    ) {
        val rendered = Templates.render(kind, reservation)

        userId?.let { notifications.insert(it, restaurantId, kind, rendered.title, rendered.body) }
        email?.takeIf(String::isNotBlank)?.let {
            emails.queue(to = it, templateKey = kind.name, subject = rendered.title, html = rendered.html)
        }

        if (userId == null && email.isNullOrBlank()) {
            log.debug("no route to reach the guest for {} ({})", reservation.code, kind)
        }
    }
}
