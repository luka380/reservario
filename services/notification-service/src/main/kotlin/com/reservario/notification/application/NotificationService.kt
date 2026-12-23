package com.reservario.notification.application

import com.reservario.notification.domain.Language
import com.reservario.notification.domain.Notice
import com.reservario.notification.domain.Templates
import com.reservario.notification.infrastructure.EmailRepository
import com.reservario.notification.infrastructure.NotificationRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.util.UUID

/** Whoever a message is for, by whatever ways there are to reach them. */
data class Recipient(
    val userId: UUID?,
    val email: String? = null,
    val language: Language = Language.SERBIAN,
)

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
    @Value("\${reservario.web-url}") private val webUrl: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** [path] is the page in the app the message is about, from its root. */
    fun deliver(
        notice: Notice,
        restaurantId: UUID?,
        to: Recipient,
        path: String? = null,
    ) {
        val rendered = Templates.render(notice, to.language, path?.let { webUrl.trimEnd('/') + it })

        to.userId?.let { notifications.insert(it, restaurantId, notice.kind, rendered.title, rendered.body, path) }
        to.email?.takeIf(String::isNotBlank)?.let {
            emails.queue(
                to = it,
                templateKey = notice.kind.name,
                subject = rendered.title,
                html = rendered.html,
                locale = to.language.code,
            )
        }

        if (to.userId == null && to.email.isNullOrBlank()) log.debug("no route to deliver {}", notice.kind)
    }
}
